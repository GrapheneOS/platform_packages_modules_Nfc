// Copyright (C) 2026 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

//! Parsing of NCI RF discovery parameters into framework representation.
//! Specs referenced: NFC Forum Activity Specification, NFC Forum Digital Specification
//!
//! Note that TechPollParams structures are specifically focused on extracting portions of the
//! information used by the callbacks we're required to implement. Information is dropped if
//! unused, and not parsed further if we do not interpret it directly.

use crate::framework::{TagTechnology, Target, TechExtras};
use crate::packets::nci::{
    NfcAIsoDepPollModeActivationParameters, NfcAPollModeTechnologySpecificParameters,
    NfcBIsoDepPollModeActivationParameters, NfcBPollModeTechnologySpecificParameters,
    NfcFPollModeTechnologySpecificParameters, NfcVPollModeTechnologySpecificParameters,
    RfProtocolType, RfTechnologyAndMode, SensBRes, SensFRes, T3tPollModeActivationParameters,
};
use bytes::Bytes;
use pdl_runtime::Packet;

/// Response to a sense + select, sent during polling
pub(crate) struct TechAPollParams {
    /// Response to a sense request, sent during polling. This is sent at a layer below NCI.
    ///
    /// Highest two bits indicate nfcid size 4/7/10. Unused because NCI has additional framing data
    /// for nfcid.
    ///
    /// Next bit is reserved 0
    ///
    /// Remaining 5 bits form the Bit frame SDD, should have one bit set amongst all or none.
    /// This is used for subsequent SEL requests to identify devices from one another.
    pub sens_res: [u8; 2],
    /// NFC ID - 4/7/10 bytes.
    pub nfcid1: Vec<u8>,
    /// Response to the select request, used to activate a specific device, see Table 20 of the
    /// digital spec.
    pub sel_rsp: u8,
}

impl TryFrom<&[u8]> for TechAPollParams {
    type Error = pdl_runtime::DecodeError;

    fn try_from(data: &[u8]) -> Result<Self, Self::Error> {
        let (params, _) = NfcAPollModeTechnologySpecificParameters::decode(data)?;
        let sens_res = params.sens_res().to_le_bytes();
        let nfcid1 = params.nfcid1().clone();
        let sel_rsp = params.sel_res();
        Ok(TechAPollParams { sens_res, nfcid1, sel_rsp })
    }
}

/// Response to a SENSB_REQ request, sent during polling
pub(crate) struct TechBPollParams {
    /// NFC ID, 1 or 4 bytes.
    pub nfcid0: [u8; 4],
    /// Information about which applications are running on the listener
    pub app_data: [u8; 4],
    /// Protocol parameters supported by the listenter
    pub prot_info: [u8; 3],
}

impl TryFrom<&[u8]> for TechBPollParams {
    type Error = pdl_runtime::DecodeError;

    /// Parses NFC-B Poll parameters.
    /// Note: `prot_info` is padded with 0 if it is shorter than 3 bytes.
    fn try_from(data: &[u8]) -> Result<Self, Self::Error> {
        let (params, _) = NfcBPollModeTechnologySpecificParameters::decode(data)?;
        let (sensb_res, _) = SensBRes::decode(params.sensb_res())?;
        let nfcid0 = *sensb_res.nfcid0();
        let app_data = *sensb_res.app_data();
        let mut prot_info = [0; 3];
        let pi = sensb_res.prot_info();
        let copy_len = pi.len().min(3);
        prot_info[0..copy_len].copy_from_slice(&pi[0..copy_len]);
        Ok(TechBPollParams { nfcid0, app_data, prot_info })
    }
}

/// Response to SENSF request
pub(crate) struct TechFPollParams {
    /// NFC ID, always 8 bytes
    pub nfcid2: [u8; 8],
    /// IC vs ROM and max response time (T3T)
    pub pmm: [u8; 8],
    /// System code for T3T routing
    pub system_code: Option<[u8; 2]>,
}

impl TryFrom<(&[u8], Option<&[u8]>)> for TechFPollParams {
    type Error = pdl_runtime::DecodeError;

    fn try_from(args: (&[u8], Option<&[u8]>)) -> Result<Self, Self::Error> {
        let (tech_data, act_data) = args;
        let (params, _) = NfcFPollModeTechnologySpecificParameters::decode(tech_data)?;
        let (sensf_res, _) = SensFRes::decode(params.sensf_res())?;
        let nfcid2 = *sensf_res.nfcid2();
        let pmm = *sensf_res.pmm();

        let system_code = if let Some(act) = act_data {
            match T3tPollModeActivationParameters::decode(act) {
                Ok((act_params, _)) => {
                    act_params.system_codes().first().map(|sc| *sc.system_code())
                }
                Err(e) => {
                    log::warn!("Failed to decode T3T activation parameters: {:?}", e);
                    None
                }
            }
        } else {
            None
        };

        Ok(TechFPollParams { nfcid2, pmm, system_code })
    }
}

/// Response to INVENTORY request
pub(crate) struct TechVPollParams {
    /// Zero for non-error
    pub res_flag: u8,
    /// Data Storage Format Identifier
    pub dsfid: u8,
    /// NFC-V unique identifier
    pub uid: [u8; 8],
}

impl TryFrom<&[u8]> for TechVPollParams {
    type Error = pdl_runtime::DecodeError;

    fn try_from(tech_data: &[u8]) -> Result<Self, Self::Error> {
        let (params, _) = NfcVPollModeTechnologySpecificParameters::decode(tech_data)?;
        let res_flag = params.res_flag();
        let dsfid = params.dsfid();
        let uid = *params.uid();
        Ok(TechVPollParams { res_flag, dsfid, uid })
    }
}

/// Parses ISO-DEP Historical bytes according to ISO/IEC 14443-4 ATS.
fn parse_historical_bytes(ats: &[u8]) -> Option<Bytes> {
    if ats.len() < 2 {
        return None;
    }
    let t0 = ats[1];
    let offset = 2 + (t0 & 0x70).count_ones() as usize;
    (ats.len() > offset).then(|| Bytes::copy_from_slice(&ats[offset..]))
}

/// Parses ISO-DEP High Layer Response according to ISO/IEC 14443-4 ATTRIB_RES.
fn parse_hi_layer_response(attrib_res: &[u8]) -> Option<Bytes> {
    (attrib_res.len() > 1).then(|| Bytes::copy_from_slice(&attrib_res[1..]))
}

fn map_nfc_a_tech_extras(tech_data: &[u8]) -> Option<TechExtras> {
    TechAPollParams::try_from(tech_data).ok().map(|params| {
        let sak = params.sel_rsp as u16;
        TechExtras::NfcA { sak, atqa: params.sens_res }
    })
}

pub(crate) fn map_target_tech(
    protocol: RfProtocolType,
    mode: RfTechnologyAndMode,
    tech_data: &[u8],
    act_data: Option<&[u8]>,
    nfa_prop_cfg: Option<&[u8]>,
) -> (TagTechnology, TechExtras) {
    let protocol_bprime = nfa_prop_cfg.and_then(|cfg| cfg.get(1).copied()).unwrap_or(0x81);
    let protocol_kovio = nfa_prop_cfg.and_then(|cfg| cfg.get(4).copied()).unwrap_or(0x8A);
    let protocol_mifare = nfa_prop_cfg.and_then(|cfg| cfg.get(5).copied()).unwrap_or(0x80);
    let poll_kovio = nfa_prop_cfg.and_then(|cfg| cfg.get(6).copied()).unwrap_or(0x77);
    let poll_bprime = nfa_prop_cfg.and_then(|cfg| cfg.get(7).copied()).unwrap_or(0x74);

    match protocol {
        RfProtocolType::T1t => {
            let extras = map_nfc_a_tech_extras(tech_data).unwrap_or(TechExtras::None);
            (TagTechnology::Iso14443_3a, extras)
        }
        RfProtocolType::T2t => {
            let extras = map_nfc_a_tech_extras(tech_data).unwrap_or(TechExtras::None);
            (TagTechnology::Iso14443_3a, extras)
        }
        RfProtocolType::T3t => {
            if let Ok(params) = TechFPollParams::try_from((tech_data, act_data)) {
                (
                    TagTechnology::Felica,
                    TechExtras::NfcF { pmm: params.pmm, sc: params.system_code },
                )
            } else {
                (TagTechnology::Unknown, TechExtras::None)
            }
        }
        RfProtocolType::IsoDep => {
            let mut historical_bytes = None;
            let mut hi_layer_response = None;
            if let Some(act) = act_data {
                if mode == RfTechnologyAndMode::NfcAPassivePollMode {
                    if let Ok((rats_params, _)) =
                        NfcAIsoDepPollModeActivationParameters::decode(act)
                    {
                        historical_bytes = parse_historical_bytes(rats_params.rats_response());
                    }
                } else if mode == RfTechnologyAndMode::NfcBPassivePollMode {
                    if let Ok((attrib_params, _)) =
                        NfcBIsoDepPollModeActivationParameters::decode(act)
                    {
                        hi_layer_response =
                            parse_hi_layer_response(attrib_params.attrib_response());
                    }
                } else {
                    log::warn!("Unexpected IsoDep activation mode: {:?}", mode);
                }
            }
            (TagTechnology::Iso14443_4, TechExtras::IsoDep { historical_bytes, hi_layer_response })
        }
        RfProtocolType::T5t => {
            if let Ok(params) = TechVPollParams::try_from(tech_data) {
                (
                    TagTechnology::V,
                    TechExtras::NfcV { resp_flags: params.res_flag, dsfid: params.dsfid },
                )
            } else {
                (TagTechnology::Unknown, TechExtras::None)
            }
        }
        RfProtocolType::Proprietary(val) => {
            let val = *val;
            if val == protocol_mifare && mode == RfTechnologyAndMode::NfcAPassivePollMode {
                let extras = TechAPollParams::try_from(tech_data)
                    .map(|params| TechExtras::MifareClassic {
                        sak: params.sel_rsp as u16,
                        atqa: params.sens_res,
                    })
                    .unwrap_or(TechExtras::None);
                (TagTechnology::MifareClassic, extras)
            } else if val == protocol_kovio
                && matches!(mode, RfTechnologyAndMode::ProprietaryPollMode(p) if *p == poll_kovio)
            {
                (TagTechnology::KovioBarcode, TechExtras::NfcBarcode { barcode_type: 1 })
            } else if val == protocol_bprime
                && matches!(mode, RfTechnologyAndMode::ProprietaryPollMode(p) if *p == poll_bprime)
            {
                let extras = TechBPollParams::try_from(tech_data)
                    .map(|params| TechExtras::NfcB {
                        app_data: params.app_data,
                        prot_info: params.prot_info,
                    })
                    .unwrap_or(TechExtras::None);
                (TagTechnology::Iso14443_3b, extras)
            } else {
                (TagTechnology::Unknown, TechExtras::None)
            }
        }
        _ => (TagTechnology::Unknown, TechExtras::None),
    }
}

pub(crate) fn expand_targets(
    protocol: RfProtocolType,
    mode: RfTechnologyAndMode,
    handle: u32,
    tech_data: &[u8],
    act_data: Option<&[u8]>,
    nfa_prop_cfg: Option<&[u8]>,
) -> Vec<Target> {
    let (tech, extras) = map_target_tech(protocol, mode, tech_data, act_data, nfa_prop_cfg);
    let mut targets = vec![Target { technology: tech, protocol, extras, handle }];
    if tech == TagTechnology::Iso14443_4 {
        if mode == RfTechnologyAndMode::NfcAPassivePollMode {
            let nfc_a_extras = map_nfc_a_tech_extras(tech_data).unwrap_or(TechExtras::None);
            targets.push(Target {
                technology: TagTechnology::Iso14443_3a,
                protocol,
                extras: nfc_a_extras,
                handle,
            });
        } else if mode == RfTechnologyAndMode::NfcBPassivePollMode {
            let nfc_b_extras = TechBPollParams::try_from(tech_data)
                .map(|params| TechExtras::NfcB {
                    app_data: params.app_data,
                    prot_info: params.prot_info,
                })
                .unwrap_or(TechExtras::None);
            targets.push(Target {
                technology: TagTechnology::Iso14443_3b,
                protocol,
                extras: nfc_b_extras,
                handle,
            });
        }
    } else if tech == TagTechnology::MifareClassic {
        let nfc_a_extras = map_nfc_a_tech_extras(tech_data).unwrap_or(TechExtras::None);
        targets.push(Target {
            technology: TagTechnology::Iso14443_3a,
            protocol,
            extras: nfc_a_extras,
            handle,
        });
    }

    if protocol == RfProtocolType::T2t {
        if let Ok(params) = TechAPollParams::try_from(tech_data) {
            let sak = params.sel_rsp;
            let uid = &params.nfcid1;
            if sak == 0x00 && uid.first() == Some(&0x04) {
                targets.push(Target {
                    technology: TagTechnology::MifareUl,
                    protocol,
                    extras: TechExtras::MifareUltralight { is_ul_c: false },
                    handle,
                });
            }
        }
    }

    targets
}

pub(crate) fn extract_uid(mode: RfTechnologyAndMode, tech_data: &[u8], act_data: &[u8]) -> Vec<u8> {
    match mode {
        RfTechnologyAndMode::NfcAPassivePollMode => {
            if let Ok(params) = TechAPollParams::try_from(tech_data) {
                params.nfcid1
            } else {
                vec![]
            }
        }
        RfTechnologyAndMode::NfcBPassivePollMode => {
            if let Ok(params) = TechBPollParams::try_from(tech_data) {
                params.nfcid0.to_vec()
            } else {
                vec![]
            }
        }
        RfTechnologyAndMode::NfcFPassivePollMode => {
            if let Ok(params) = TechFPollParams::try_from((tech_data, Some(act_data))) {
                params.nfcid2.to_vec()
            } else {
                vec![]
            }
        }
        RfTechnologyAndMode::NfcVPassivePollMode => {
            if let Ok(params) = TechVPollParams::try_from(tech_data) {
                let mut uid = params.uid;
                uid.reverse();
                uid.to_vec()
            } else {
                vec![]
            }
        }
        _ => vec![],
    }
}
