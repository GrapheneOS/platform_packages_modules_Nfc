//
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
//

#include <gmock/gmock.h>
#include <gtest/gtest.h>

#include <memory>
#include <vector>

#include "debug_nfcsnoop.h"
#include "gki.h"
#include "nfc_api.h"
#include "nfc_int.h"
#include "nfc_target.h"
#include "rw_api.h"
#include "rw_int.h"

// Internal MFC states and constants from rw_mfc.cc
#define RW_MFC_STATE_NOT_ACTIVATED 0x00
#define RW_MFC_STATE_IDLE 0x01
#define RW_MFC_STATE_DETECT_NDEF 0x02
#define RW_MFC_STATE_READ_NDEF 0x03
#define RW_MFC_STATE_UPDATE_NDEF 0x04
#define RW_MFC_STATE_PRESENCE_CHECK 0x05
#define RW_MFC_STATE_SET_READ_ONLY 0x06
#define RW_MFC_STATE_DETECT_TLV 0x7
#define RW_MFC_STATE_NDEF_FORMAT 0x8
#define RW_MFC_STATE_DETECT_MAD 0x09

#define RW_MFC_SUBSTATE_NONE 0x00
#define RW_MFC_SUBSTATE_IDLE 0x01
#define RW_MFC_SUBSTATE_WAIT_ACK 0x02
#define RW_MFC_SUBSTATE_READ_BLOCK 0x03
#define RW_MFC_SUBSTATE_FORMAT_BLOCK 0x04
#define RW_MFC_SUBSTATE_WRITE_BLOCK 0x05

#define RW_MFC_LONG_TLV_SIZE 4
#define RW_MFC_SHORT_TLV_SIZE 2
#define RW_MFC_4K_Support 0x10
#define RW_MFC_1K_BLOCK_SIZE 16

extern tNFC_CB nfc_cb;
extern tRW_CB rw_cb;

extern void gki_buffer_init(void);

class MockRwCallback {
 public:
  MOCK_METHOD(void, handler, (tRW_EVENT event, tRW_DATA* p_data));
};

static MockRwCallback* g_mock_cb = nullptr;

static void test_rw_cback(tRW_EVENT event, tRW_DATA* p_data) {
  if (g_mock_cb) {
    g_mock_cb->handler(event, p_data);
  }
}

static void mock_hal_write(uint16_t data_len, uint8_t* p_data) {
  (void)data_len;
  (void)p_data;
}

static tHAL_NFC_ENTRY s_hal_entry = {
    .initialize = nullptr,
    .terminate = nullptr,
    .open = nullptr,
    .close = nullptr,
    .core_initialized = nullptr,
    .write = mock_hal_write,
    .prediscover = nullptr,
    .control_granted = nullptr,
    .power_cycle = nullptr,
    .get_max_ee = nullptr,
};

class RwMfcTest : public ::testing::Test {
 protected:
  void SetUp() override {
    gki_buffer_init();
    debug_nfcsnoop_init();
    g_mock_cb = &mock_cb_;
    memset(&rw_cb, 0, sizeof(tRW_CB));
    rw_cb.p_cback = test_rw_cback;

    memset(&nfc_cb, 0, sizeof(tNFC_CB));
    nfc_cb.p_hal = &s_hal_entry;
    nfc_cb.nfc_state = NFC_STATE_OPEN;
    nfc_cb.conn_id[0] = 1;
    nfc_cb.conn_cb[0].id = NFC_RF_CONN_ID;
    nfc_cb.conn_cb[0].conn_id = NFC_RF_CONN_ID;
    nfc_cb.conn_cb[0].buff_size = 255;
    nfc_cb.conn_cb[0].num_buff = 1;
  }

  void TearDown() override {
    if (rw_cb.tcb.mfc.p_cur_cmd_buf) {
      GKI_freebuf(rw_cb.tcb.mfc.p_cur_cmd_buf);
      rw_cb.tcb.mfc.p_cur_cmd_buf = nullptr;
    }
    g_mock_cb = nullptr;
    memset(&rw_cb, 0, sizeof(tRW_CB));
    memset(&nfc_cb, 0, sizeof(tNFC_CB));
  }

  void InitMfcTag(uint8_t selres = 0) {
    uint8_t uid[MFC_UID_LEN] = {0x12, 0x34, 0x56, 0x78};
    EXPECT_EQ(rw_mfc_select(selres, uid), NFC_STATUS_OK);
  }

  tNFC_CONN_CBACK* GetRfConnCback() {
    return nfc_cb.conn_cb[NFC_RF_CONN_ID].p_cback;
  }

  NFC_HDR* MakeResponseBuffer(const std::vector<uint8_t>& data,
                              uint16_t offset = 0) {
    uint16_t buf_size = sizeof(NFC_HDR) + offset + data.size() + 16;
    NFC_HDR* p_buf = (NFC_HDR*)GKI_getbuf(buf_size);
    if (!p_buf) return nullptr;
    p_buf->offset = offset;
    p_buf->len = data.size();
    if (!data.empty()) {
      memcpy((uint8_t*)(p_buf + 1) + offset, data.data(), data.size());
    }
    return p_buf;
  }

  void SendDataRsp(const std::vector<uint8_t>& data,
                   tNFC_STATUS status = NFC_STATUS_OK) {
    tNFC_CONN_CBACK* p_cback = GetRfConnCback();
    ASSERT_NE(p_cback, nullptr);
    NFC_HDR* p_buf = MakeResponseBuffer(data);
    ASSERT_NE(p_buf, nullptr);
    tNFC_CONN conn_data;
    conn_data.data.p_data = p_buf;
    conn_data.data.status = status;
    p_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, &conn_data);
  }

  void SendErrorRsp(tNFC_STATUS status = NFC_STATUS_FAILED) {
    tNFC_CONN_CBACK* p_cback = GetRfConnCback();
    ASSERT_NE(p_cback, nullptr);
    tNFC_CONN conn_data;
    conn_data.status = status;
    p_cback(NFC_RF_CONN_ID, NFC_ERROR_CEVT, &conn_data);
  }

  MockRwCallback mock_cb_;
};

// --- MIFARE Classic 1K Tag Tests (Max Capacity: 716 bytes) ---

TEST_F(RwMfcTest, DecodeTlv_1K_ShortNdef_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Short NDEF TLV: tag=0x03, len=80 (0x50)
  p[0] = 0x03;
  p[1] = 0x50;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 80);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_SHORT_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_1K_ShortNdef_ZeroLength_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Short NDEF TLV: tag=0x03, len=0 (empty NDEF)
  p[0] = 0x03;
  p[1] = 0x00;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 0);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_SHORT_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_1K_ShortNdef_MaxShortLength_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Short NDEF TLV: tag=0x03, len=254 (0xFE)
  p[0] = 0x03;
  p[1] = 0xFE;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 254);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_SHORT_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_1K_LongNdef_ZeroLength_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Long NDEF TLV: tag=0x03, len indicator=0xFF, length=0
  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0x00;
  p[3] = 0x00;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 0);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_LONG_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_1K_LongNdef_ExactMaxCapacity_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K (max capacity: 716)

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Long NDEF TLV: tag=0x03, len indicator=0xFF, length=716 (0x02CC)
  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0x02;
  p[3] = 0xCC;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 716);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_LONG_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_1K_LongNdef_ExceedsMaxCapacityByOne_Invalid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K (max capacity: 716)

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Long NDEF TLV: tag=0x03, len indicator=0xFF, length=717 (0x02CD) -> exceeds
  // 716
  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0x02;
  p[3] = 0xCD;

  EXPECT_FALSE(rw_nfc_decodeTlv((uint8_t*)p_msg));
}

TEST_F(RwMfcTest, DecodeTlv_1K_LongNdef_MaxUInt16_Invalid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K (max capacity: 716)

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Long NDEF TLV: tag=0x03, len indicator=0xFF, length=65535 (0xFFFF)
  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0xFF;
  p[3] = 0xFF;

  EXPECT_FALSE(rw_nfc_decodeTlv((uint8_t*)p_msg));
}

// --- MIFARE Classic 4K Tag Tests (Max Capacity: 3360 bytes) ---

TEST_F(RwMfcTest, DecodeTlv_4K_ShortNdef_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = RW_MFC_4K_Support;  // MFC 4K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Short NDEF TLV: tag=0x03, len=120 (0x78)
  p[0] = 0x03;
  p[1] = 0x78;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 120);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_SHORT_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_4K_ShortNdef_ZeroLength_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = RW_MFC_4K_Support;  // MFC 4K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Short NDEF TLV: tag=0x03, len=0
  p[0] = 0x03;
  p[1] = 0x00;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 0);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_SHORT_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_4K_ShortNdef_MaxShortLength_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = RW_MFC_4K_Support;  // MFC 4K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Short NDEF TLV: tag=0x03, len=254 (0xFE)
  p[0] = 0x03;
  p[1] = 0xFE;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 254);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_SHORT_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_4K_LongNdef_ZeroLength_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = RW_MFC_4K_Support;  // MFC 4K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Long NDEF TLV: tag=0x03, len indicator=0xFF, length=0
  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0x00;
  p[3] = 0x00;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 0);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_LONG_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_4K_ExactMaxCapacity3360_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = RW_MFC_4K_Support;  // MFC 4K (max capacity: 3360)

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Long NDEF TLV: tag=0x03, len indicator=0xFF, length=3360 (0x0D20)
  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0x0D;
  p[3] = 0x20;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 3360);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_LONG_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_4K_ExceedsMaxCapacityByOne_Invalid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = RW_MFC_4K_Support;  // MFC 4K (max capacity: 3360)

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Long NDEF TLV: tag=0x03, len indicator=0xFF, length=3361 (0x0D21) ->
  // exceeds 3360
  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0x0D;
  p[3] = 0x21;

  EXPECT_FALSE(rw_nfc_decodeTlv((uint8_t*)p_msg));
}

TEST_F(RwMfcTest, DecodeTlv_4K_MaxUInt16_Invalid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = RW_MFC_4K_Support;  // MFC 4K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Long NDEF TLV: tag=0x03, len indicator=0xFF, length=65535 (0xFFFF)
  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0xFF;
  p[3] = 0xFF;

  EXPECT_FALSE(rw_nfc_decodeTlv((uint8_t*)p_msg));
}

// --- TLV Header Structure & Malformed Input Tests ---

TEST_F(RwMfcTest, DecodeTlv_NullTlvPrefix_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // 2 leading NULL TLVs (0x00), followed by short NDEF TLV (tag=0x03, len=42)
  p[0] = 0x00;
  p[1] = 0x00;
  p[2] = 0x03;
  p[3] = 0x2A;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 42);
  EXPECT_EQ(p_mfc->ndef_start_pos, 2 + RW_MFC_SHORT_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_AllNullTlvs_Invalid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 8;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Buffer containing only NULL TLVs (0x00)
  memset(p, 0x00, 8);

  EXPECT_FALSE(rw_nfc_decodeTlv((uint8_t*)p_msg));
}

TEST_F(RwMfcTest, DecodeTlv_WithOffset_Valid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;  // MFC 1K

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 4;
  p_msg->len = 12;
  uint8_t* p = (uint8_t*)(p_msg + 1) + p_msg->offset;

  // Short NDEF TLV located after offset: tag=0x03, len=50
  p[0] = 0x03;
  p[1] = 0x32;

  EXPECT_TRUE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_NDEF_TLV);
  EXPECT_EQ(p_mfc->ndef_length, 50);
  EXPECT_EQ(p_mfc->ndef_start_pos, RW_MFC_SHORT_TLV_SIZE);
}

TEST_F(RwMfcTest, DecodeTlv_UnknownTlv_Invalid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 16;
  uint8_t* p = (uint8_t*)(p_msg + 1);

  // Proprietary TLV (tag != 0x03, e.g. 0x04)
  p[0] = 0x04;
  p[1] = 0x10;

  EXPECT_FALSE(rw_nfc_decodeTlv((uint8_t*)p_msg));
  EXPECT_EQ(p_mfc->tlv_detect, TAG_PROPRIETARY_TLV);
}

TEST_F(RwMfcTest, DecodeTlv_TruncatedShortHeader_Invalid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len = 1;  // Only tag byte, length byte missing (i + 1 >= len)
  uint8_t* p = (uint8_t*)(p_msg + 1);

  p[0] = 0x03;

  EXPECT_FALSE(rw_nfc_decodeTlv((uint8_t*)p_msg));
}

TEST_F(RwMfcTest, DecodeTlv_TruncatedLongHeader_Invalid) {
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->selres = 0;

  uint8_t raw_data[sizeof(NFC_HDR) + 16] = {0};
  NFC_HDR* p_msg = (NFC_HDR*)raw_data;
  p_msg->offset = 0;
  p_msg->len =
      3;  // Long format needs tag + 0xFF + 2 length bytes (i + 3 >= len)
  uint8_t* p = (uint8_t*)(p_msg + 1);

  p[0] = 0x03;
  p[1] = 0xFF;
  p[2] = 0x01;

  EXPECT_FALSE(rw_nfc_decodeTlv((uint8_t*)p_msg));
}

// ============================================================================
// --- Section 2: Selection (rw_mfc_select) Tests ---
// ============================================================================

TEST_F(RwMfcTest, Select_Mfc1K_Success) {
  uint8_t uid[MFC_UID_LEN] = {0x11, 0x22, 0x33, 0x44};

  EXPECT_EQ(rw_mfc_select(0, uid), NFC_STATUS_OK);

  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  EXPECT_EQ(p_mfc->state, RW_MFC_STATE_IDLE);
  EXPECT_EQ(p_mfc->substate, RW_MFC_SUBSTATE_IDLE);
  EXPECT_EQ(p_mfc->next_block.block, 1);
  EXPECT_EQ(p_mfc->last_block_accessed.block, 0xFFFF);
  EXPECT_EQ(p_mfc->selres, 0);
  EXPECT_EQ(memcmp(p_mfc->uid, uid, MFC_UID_LEN), 0);
  EXPECT_NE(p_mfc->p_cur_cmd_buf, nullptr);
  EXPECT_NE(GetRfConnCback(), nullptr);
}

TEST_F(RwMfcTest, Select_Mfc4K_Success) {
  uint8_t uid[MFC_UID_LEN] = {0xAA, 0xBB, 0xCC, 0xDD};

  EXPECT_EQ(rw_mfc_select(RW_MFC_4K_Support, uid), NFC_STATUS_OK);

  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  EXPECT_EQ(p_mfc->state, RW_MFC_STATE_IDLE);
  EXPECT_EQ(p_mfc->substate, RW_MFC_SUBSTATE_IDLE);
  EXPECT_EQ(p_mfc->next_block.block, 1);
  EXPECT_EQ(p_mfc->selres, RW_MFC_4K_Support);
  for (int i = 0; i < 40; i++) {
    EXPECT_FALSE(p_mfc->mifare_ndefsector[i]);
  }
}

// ============================================================================
// --- Section 3: Presence Check (RW_MfcPresenceCheck) Tests ---
// ============================================================================

TEST_F(RwMfcTest, PresenceCheck_Busy_WhenNotIdle) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_READ_NDEF;

  uint8_t auth_cmd[12] = {0};
  EXPECT_EQ(RW_MfcPresenceCheck(auth_cmd), NFC_STATUS_BUSY);
}

TEST_F(RwMfcTest, PresenceCheck_Success_And_Rsp_Ok) {
  InitMfcTag();

  uint8_t auth_cmd[12] = {0x60, 0x04, 0x11, 0x22, 0x33, 0x44,
                          0xD3, 0xF7, 0xD3, 0xF7, 0xD3, 0xF7};
  EXPECT_EQ(RW_MfcPresenceCheck(auth_cmd), NFC_STATUS_OK);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_PRESENCE_CHECK);

  EXPECT_CALL(mock_cb_, handler(RW_MFC_PRES_CHECK_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->raw_frame.status, NFC_STATUS_OK);
      }));

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, PresenceCheck_Rsp_Failure) {
  InitMfcTag();

  uint8_t auth_cmd[12] = {0};
  EXPECT_EQ(RW_MfcPresenceCheck(auth_cmd), NFC_STATUS_OK);

  EXPECT_CALL(mock_cb_, handler(RW_MFC_PRES_CHECK_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->raw_frame.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01});
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, PresenceCheck_ErrorCevt) {
  InitMfcTag();

  uint8_t auth_cmd[12] = {0};
  EXPECT_EQ(RW_MfcPresenceCheck(auth_cmd), NFC_STATUS_OK);

  EXPECT_CALL(mock_cb_, handler(RW_MFC_PRES_CHECK_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendErrorRsp(NFC_STATUS_FAILED);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

// ============================================================================
// --- Section 4: Connection Callback (rw_mfc_conn_cback) Tests ---
// ============================================================================

TEST_F(RwMfcTest, ConnCback_NullData_ReturnsEarly) {
  InitMfcTag();
  tNFC_CONN_CBACK* p_cback = GetRfConnCback();
  ASSERT_NE(p_cback, nullptr);

  p_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, nullptr);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, ConnCback_InvalidConnId_ReturnsEarly) {
  InitMfcTag();
  tNFC_CONN_CBACK* p_cback = GetRfConnCback();
  ASSERT_NE(p_cback, nullptr);

  tNFC_CONN conn_data = {};
  p_cback(NFC_RF_CONN_ID + 1, NFC_DATA_CEVT, &conn_data);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, ConnCback_CreateAndCloseEvents_Ignored) {
  InitMfcTag();
  tNFC_CONN_CBACK* p_cback = GetRfConnCback();
  ASSERT_NE(p_cback, nullptr);

  tNFC_CONN conn_data = {};
  p_cback(NFC_RF_CONN_ID, NFC_CONN_CREATE_CEVT, &conn_data);
  p_cback(NFC_RF_CONN_ID, NFC_CONN_CLOSE_CEVT, &conn_data);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, ConnCback_DeactivateEvent_CleansUp) {
  InitMfcTag();
  tNFC_CONN_CBACK* p_cback = GetRfConnCback();
  ASSERT_NE(p_cback, nullptr);

  tNFC_CONN conn_data = {};
  p_cback(NFC_RF_CONN_ID, NFC_DEACTIVATE_CEVT, &conn_data);

  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_NOT_ACTIVATED);
  EXPECT_EQ(rw_cb.tcb.mfc.p_cur_cmd_buf, nullptr);
  EXPECT_EQ(GetRfConnCback(), nullptr);
}

TEST_F(RwMfcTest, ConnCback_ErrorCevt_WhenIdle) {
  InitMfcTag();

  EXPECT_CALL(mock_cb_, handler(RW_MFC_INTF_ERROR_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));
  EXPECT_CALL(mock_cb_, handler(RW_MFC_RAW_FRAME_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->raw_frame.status, NFC_STATUS_FAILED);
      }));

  SendErrorRsp(NFC_STATUS_FAILED);
}

TEST_F(RwMfcTest, ConnCback_ErrorCevt_WhenNotActivated) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_NOT_ACTIVATED;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_INTF_ERROR_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendErrorRsp(NFC_STATUS_FAILED);
}

TEST_F(RwMfcTest, ConnCback_DataCevt_ErrorStatus_FallsThrough) {
  InitMfcTag();

  EXPECT_CALL(mock_cb_, handler(RW_MFC_INTF_ERROR_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));
  EXPECT_CALL(mock_cb_, handler(RW_MFC_RAW_FRAME_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->raw_frame.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01}, NFC_STATUS_FAILED);
}

TEST_F(RwMfcTest, ConnCback_Idle_UnexpectedRawFrame_WithCallback) {
  InitMfcTag();

  EXPECT_CALL(mock_cb_, handler(RW_MFC_RAW_FRAME_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->raw_frame.status, NFC_STATUS_OK);
        ASSERT_NE(p_data->raw_frame.p_data, nullptr);
        GKI_freebuf(p_data->raw_frame.p_data);
      }));

  SendDataRsp({0x00, 0x11, 0x22});
}

TEST_F(RwMfcTest, ConnCback_Idle_UnexpectedRawFrame_WithoutCallback) {
  InitMfcTag();
  rw_cb.p_cback = nullptr;

  SendDataRsp({0x00, 0x11, 0x22});
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, ConnCback_NullDataInNonIdleState) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_READ_NDEF;

  tNFC_CONN_CBACK* p_cback = GetRfConnCback();
  ASSERT_NE(p_cback, nullptr);

  tNFC_CONN conn_data = {};
  conn_data.data.p_data = nullptr;
  conn_data.data.status = NFC_STATUS_OK;

  p_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, &conn_data);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_READ_NDEF);
}

TEST_F(RwMfcTest, ConnCback_InvalidState_LogsError) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = 0xFF;

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.state, 0xFF);
}

// ============================================================================
// --- Section 5: NDEF Detection (RW_MfcDetectNDef & Subroutines) Tests ---
// ============================================================================

TEST_F(RwMfcTest, DetectNDef_Success) {
  InitMfcTag();

  EXPECT_EQ(RW_MfcDetectNDef(), NFC_STATUS_OK);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_DETECT_MAD);
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 1);

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_READ_BLOCK);
}

TEST_F(RwMfcTest, DetectNDef_Busy) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_UPDATE_NDEF;

  EXPECT_EQ(RW_MfcDetectNDef(), NFC_STATUS_BUSY);
}

TEST_F(RwMfcTest, MadDetect_WaitAck_Success_And_Fail) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_MAD;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.tcb.mfc.current_block = 1;
  rw_cb.tcb.mfc.next_block.block = 1;

  SendDataRsp({0x00});
  EXPECT_TRUE(rw_cb.tcb.mfc.next_block.auth);
  EXPECT_EQ(rw_cb.tcb.mfc.sector_authentified, 0);

  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_MAD;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01});
  EXPECT_FALSE(rw_cb.tcb.mfc.next_block.auth);
}

TEST_F(RwMfcTest, MadDetect_1K_FullFlow_Success) {
  InitMfcTag(0);

  EXPECT_EQ(RW_MfcDetectNDef(), NFC_STATUS_OK);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_DETECT_MAD);

  // Auth ACK for sector 0
  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_READ_BLOCK);

  std::vector<uint8_t> mad_b1 = {0x14, 0x01, 0x03, 0xE1, 0x03, 0xE1,
                                 0x03, 0xE1, 0x03, 0xE1, 0x03, 0xE1,
                                 0x03, 0xE1, 0x03, 0xE1};
  SendDataRsp(mad_b1);
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 2);

  std::vector<uint8_t> mad_b2 = {0x03, 0xE1, 0x03, 0xE1, 0x03, 0xE1,
                                 0x03, 0xE1, 0x03, 0xE1, 0x03, 0xE1,
                                 0x03, 0xE1, 0x03, 0xE1};
  SendDataRsp(mad_b2);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_DETECT_TLV);
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 4);

  // Auth ACK for sector 1
  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_READ_BLOCK);

  std::vector<uint8_t> ndef_block(16, 0);
  ndef_block[0] = 0x03;
  ndef_block[1] = 20;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_OK);
        EXPECT_EQ(p_data->ndef.cur_size, 20);
        EXPECT_EQ(p_data->ndef.max_size, 716);
        EXPECT_TRUE(p_data->ndef.flags & RW_NDEF_FL_FORMATED);  // NOTYPO
      }));

  SendDataRsp(ndef_block);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, MadDetect_4K_FullFlow_Success) {
  InitMfcTag(RW_MFC_4K_Support);

  EXPECT_EQ(RW_MfcDetectNDef(), NFC_STATUS_OK);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_DETECT_MAD);

  // Auth ACK for sector 0
  SendDataRsp({0x00});

  std::vector<uint8_t> mad_b1 = {0x14, 0x01, 0x03, 0xE1, 0x03, 0xE1,
                                 0x03, 0xE1, 0x03, 0xE1, 0x03, 0xE1,
                                 0x03, 0xE1, 0x03, 0xE1};
  SendDataRsp(mad_b1);

  std::vector<uint8_t> mad_b2 = {0x03, 0xE1, 0x03, 0xE1, 0x03, 0xE1,
                                 0x03, 0xE1, 0x03, 0xE1, 0x03, 0xE1,
                                 0x03, 0xE1, 0x03, 0xE1};
  SendDataRsp(mad_b2);
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 64);

  // Auth ACK for sector 16 (MAD2)
  SendDataRsp({0x00});

  SendDataRsp(mad_b1);
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 65);

  SendDataRsp(mad_b2);
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 66);

  SendDataRsp(mad_b2);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_DETECT_TLV);
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 4);

  // Auth ACK for sector 1
  SendDataRsp({0x00});

  std::vector<uint8_t> ndef_block(16, 0);
  ndef_block[0] = 0x03;
  ndef_block[1] = 50;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_OK);
        EXPECT_EQ(p_data->ndef.cur_size, 50);
        EXPECT_EQ(p_data->ndef.max_size, 3360);
      }));

  SendDataRsp(ndef_block);
}

TEST_F(RwMfcTest, MadDetect_InvalidLength_TriggersError) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_MAD;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_READ_BLOCK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01, 0x02, 0x03});
}

TEST_F(RwMfcTest, TlvDetect_WaitAck_Success_And_Fail) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_TLV;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.tcb.mfc.current_block = 4;
  rw_cb.tcb.mfc.next_block.block = 4;

  SendDataRsp({0x00});
  EXPECT_TRUE(rw_cb.tcb.mfc.next_block.auth);
  EXPECT_EQ(rw_cb.tcb.mfc.sector_authentified, 1);

  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_TLV;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01});
  EXPECT_FALSE(rw_cb.tcb.mfc.next_block.auth);
}

TEST_F(RwMfcTest, TlvDetect_TlvNotFound_Fails) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_TLV;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_READ_BLOCK;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  std::vector<uint8_t> empty_block(16, 0x00);
  SendDataRsp(empty_block);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, TlvDetect_InvalidLength_TriggersError) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_TLV;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_READ_BLOCK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01, 0x02});
}

// ============================================================================
// --- Section 6: Read NDEF (RW_MfcReadNDef) Tests ---
// ============================================================================

TEST_F(RwMfcTest, ReadNDef_ValidationErrors) {
  InitMfcTag();
  uint8_t buf[100];

  rw_cb.tcb.mfc.state = RW_MFC_STATE_READ_NDEF;
  EXPECT_EQ(RW_MfcReadNDef(buf, sizeof(buf)), NFC_STATUS_FAILED);

  rw_cb.tcb.mfc.state = RW_MFC_STATE_IDLE;
  rw_cb.tcb.mfc.ndef_status = MFC_NDEF_NOT_DETECTED;
  EXPECT_EQ(RW_MfcReadNDef(buf, sizeof(buf)), NFC_STATUS_FAILED);

  rw_cb.tcb.mfc.ndef_status = MFC_NDEF_DETECTED;
  rw_cb.tcb.mfc.ndef_length = 50;
  EXPECT_EQ(RW_MfcReadNDef(buf, 20), NFC_STATUS_FAILED);

  rw_cb.tcb.mfc.ndef_length = 0;
  EXPECT_EQ(RW_MfcReadNDef(buf, sizeof(buf)), NFC_STATUS_NOT_INITIALIZED);
}

TEST_F(RwMfcTest, ReadNDef_SingleBlock_1K_Success) {
  InitMfcTag(0);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->ndef_status = MFC_NDEF_DETECTED;
  p_mfc->ndef_length = 10;
  p_mfc->ndef_first_block = 4;
  p_mfc->ndef_start_pos = 2;

  uint8_t read_buf[100] = {0};
  EXPECT_EQ(RW_MfcReadNDef(read_buf, sizeof(read_buf)), NFC_STATUS_OK);
  EXPECT_EQ(p_mfc->state, RW_MFC_STATE_READ_NDEF);
  EXPECT_EQ(p_mfc->substate, RW_MFC_SUBSTATE_WAIT_ACK);

  // Auth ACK for sector 1
  SendDataRsp({0x00});
  EXPECT_EQ(p_mfc->substate, RW_MFC_SUBSTATE_READ_BLOCK);

  std::vector<uint8_t> block4 = {0x03, 0x0A, 'H', 'e', 'l',  'l',  'o',  'W',
                                 'o',  'r',  'l', 'd', 0xFE, 0x00, 0x00, 0x00};

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_READ_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_OK);
      }));

  SendDataRsp(block4);

  EXPECT_EQ(p_mfc->state, RW_MFC_STATE_IDLE);
  EXPECT_EQ(memcmp(read_buf, "HelloWorld", 10), 0);
  EXPECT_EQ(p_mfc->ndef_status, MFC_NDEF_READ);
}

TEST_F(RwMfcTest, ReadNDef_MultiBlock_TrailerSkip_Success) {
  InitMfcTag(0);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->ndef_status = MFC_NDEF_DETECTED;
  p_mfc->ndef_length = 30;
  p_mfc->ndef_first_block = 4;
  p_mfc->ndef_start_pos = 2;

  uint8_t read_buf[100] = {0};
  EXPECT_EQ(RW_MfcReadNDef(read_buf, sizeof(read_buf)), NFC_STATUS_OK);

  // Auth ACK for sector 1
  SendDataRsp({0x00});

  std::vector<uint8_t> b4 = {0x03, 30, 1, 2,  3,  4,  5,  6,
                             7,    8,  9, 10, 11, 12, 13, 14};
  SendDataRsp(b4);
  EXPECT_EQ(p_mfc->current_block, 5);

  std::vector<uint8_t> b5 = {15, 16, 17, 18, 19, 20, 21, 22,
                             23, 24, 25, 26, 27, 28, 29, 30};

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_READ_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_OK);
      }));

  SendDataRsp(b5);

  EXPECT_EQ(p_mfc->state, RW_MFC_STATE_IDLE);
  EXPECT_EQ(read_buf[0], 1);
  EXPECT_EQ(read_buf[29], 30);
}

TEST_F(RwMfcTest, ReadNDef_MultiBlock_4K_SectorBoundary) {
  InitMfcTag(RW_MFC_4K_Support);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  uint8_t read_buf[200] = {0};
  p_mfc->p_ndef_buffer = read_buf;
  p_mfc->state = RW_MFC_STATE_READ_NDEF;
  p_mfc->substate = RW_MFC_SUBSTATE_READ_BLOCK;
  p_mfc->sector_authentified = 15;
  p_mfc->ndef_status = MFC_NDEF_DETECTED;
  p_mfc->ndef_length = 150;
  p_mfc->ndef_first_block = 62;
  p_mfc->ndef_start_pos = 2;
  p_mfc->work_offset = 1;
  p_mfc->current_block = 62;

  std::vector<uint8_t> b62(16, 0x11);
  SendDataRsp(b62);
  EXPECT_EQ(p_mfc->next_block.block, 68);

  p_mfc->current_block = 142;
  p_mfc->sector_authentified = 32;
  p_mfc->substate = RW_MFC_SUBSTATE_READ_BLOCK;
  std::vector<uint8_t> b142(16, 0xAA);
  SendDataRsp(b142);
  EXPECT_EQ(p_mfc->next_block.block, 144);
}

TEST_F(RwMfcTest, ReadNDef_WaitAck_Success_And_Fail) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_READ_NDEF;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.tcb.mfc.current_block = 4;
  rw_cb.tcb.mfc.next_block.block = 4;

  SendDataRsp({0x00});
  EXPECT_TRUE(rw_cb.tcb.mfc.next_block.auth);
  EXPECT_EQ(rw_cb.tcb.mfc.sector_authentified, 1);

  rw_cb.tcb.mfc.state = RW_MFC_STATE_READ_NDEF;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.tcb.mfc.current_block = 130;
  rw_cb.tcb.mfc.next_block.block = 130;
  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.sector_authentified, 32);

  rw_cb.tcb.mfc.state = RW_MFC_STATE_READ_NDEF;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_READ_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01});
}

TEST_F(RwMfcTest, ReadNDef_TlvDecodeMismatch_Rollback) {
  InitMfcTag(0);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->ndef_status = MFC_NDEF_DETECTED;
  p_mfc->ndef_length = 20;
  p_mfc->ndef_first_block = 4;
  p_mfc->ndef_start_pos = 2;

  uint8_t read_buf[100] = {0};
  EXPECT_EQ(RW_MfcReadNDef(read_buf, sizeof(read_buf)), NFC_STATUS_OK);

  // Auth ACK
  SendDataRsp({0x00});

  std::vector<uint8_t> mismatch_block = {0x03, 30, 0, 0, 0, 0, 0, 0,
                                         0,    0,  0, 0, 0, 0, 0, 0};

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_READ_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp(mismatch_block);
  EXPECT_EQ(p_mfc->ndef_length, 20);
}

TEST_F(RwMfcTest, ReadNDef_InvalidLength_TriggersError) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_READ_NDEF;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_READ_BLOCK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_READ_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01, 0x02});
}

// ============================================================================
// --- Section 7: Write NDEF (RW_MfcWriteNDef) Tests ---
// ============================================================================

TEST_F(RwMfcTest, WriteNDef_Busy_WhenNotIdle) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_UPDATE_NDEF;

  uint8_t data[10] = {0};
  EXPECT_EQ(RW_MfcWriteNDef(sizeof(data), data), NFC_STATUS_BUSY);
}

TEST_F(RwMfcTest, WriteNDef_WithMad_SectorSelection) {
  InitMfcTag(RW_MFC_4K_Support);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;

  p_mfc->mifare_ndefsector[33] = true;

  uint8_t data[10] = {1, 2, 3};
  EXPECT_EQ(RW_MfcWriteNDef(sizeof(data), data), NFC_STATUS_OK);
  EXPECT_EQ(p_mfc->next_block.block, 144);
}

TEST_F(RwMfcTest, WriteNDef_WithMad_4K_TrailerSkip) {
  InitMfcTag(RW_MFC_4K_Support);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  p_mfc->state = RW_MFC_STATE_UPDATE_NDEF;
  p_mfc->substate = RW_MFC_SUBSTATE_WRITE_BLOCK;
  p_mfc->sector_authentified = 15;
  p_mfc->work_offset = 10;
  p_mfc->ndef_length = 500;
  p_mfc->current_block = 62;

  SendDataRsp({0x00});
  EXPECT_EQ(p_mfc->next_block.block, 68);

  p_mfc->current_block = 142;
  p_mfc->sector_authentified = 32;
  p_mfc->substate = RW_MFC_SUBSTATE_WRITE_BLOCK;
  SendDataRsp({0x00});
  EXPECT_EQ(p_mfc->next_block.block, 144);
}

TEST_F(RwMfcTest, WriteNDef_WaitAck_Success_And_Fail) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_UPDATE_NDEF;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.tcb.mfc.current_block = 4;
  rw_cb.tcb.mfc.next_block.block = 4;

  SendDataRsp({0x00});
  EXPECT_TRUE(rw_cb.tcb.mfc.next_block.auth);

  rw_cb.tcb.mfc.state = RW_MFC_STATE_UPDATE_NDEF;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_WRITE_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01});
}

TEST_F(RwMfcTest, WriteNDef_WriteBlock_Fail) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_UPDATE_NDEF;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WRITE_BLOCK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_WRITE_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01});
}

// ============================================================================
// --- Section 8: Format NDEF (RW_MfcFormatNDef) Tests ---
// ============================================================================

TEST_F(RwMfcTest, FormatNDef_Busy_WhenNotIdle) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_NDEF_FORMAT;

  EXPECT_EQ(RW_MfcFormatNDef(), NFC_STATUS_BUSY);
}

TEST_F(RwMfcTest, FormatNDef_1K_FullSequence_Success) {
  InitMfcTag(0);

  EXPECT_EQ(RW_MfcFormatNDef(), NFC_STATUS_OK);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_NDEF_FORMAT);
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);

  // Auth ACK for sector 0
  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_FORMAT_BLOCK);
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 1);

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 2);

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 3);

  SendDataRsp({0x00});
  // Block 4 is in sector 1, so wait for auth
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 4);

  // Auth ACK for sector 1
  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 4);

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 7);

  // Sector 2 needs auth
  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 11);

  // Fast forward to block 63
  rw_cb.tcb.mfc.current_block = 63;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_FORMAT_BLOCK;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_FORMAT_CPLT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_OK);
      }));

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, FormatNDef_4K_Sequence_Success) {
  InitMfcTag(RW_MFC_4K_Support);

  EXPECT_EQ(RW_MfcFormatNDef(), NFC_STATUS_OK);
  // Auth ACK
  SendDataRsp({0x00});

  rw_cb.tcb.mfc.current_block = 63;
  rw_cb.tcb.mfc.sector_authentified = 15;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_FORMAT_BLOCK;
  SendDataRsp({0x00});
  // Sector 16 needs auth
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 64);

  // Auth ACK for sector 16
  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 64);

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 65);

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 66);

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.current_block, 67);

  rw_cb.tcb.mfc.current_block = 127;
  rw_cb.tcb.mfc.sector_authentified = 31;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_FORMAT_BLOCK;
  SendDataRsp({0x00});
  // Sector 32 needs auth
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 143);

  rw_cb.tcb.mfc.current_block = 255;
  rw_cb.tcb.mfc.sector_authentified = 39;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_FORMAT_BLOCK;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_FORMAT_CPLT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_OK);
      }));

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, FormatNDef_WaitAck_Success_And_Fail) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_NDEF_FORMAT;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.tcb.mfc.current_block = 1;
  rw_cb.tcb.mfc.next_block.block = 1;

  SendDataRsp({0x00});
  EXPECT_TRUE(rw_cb.tcb.mfc.next_block.auth);

  rw_cb.tcb.mfc.state = RW_MFC_STATE_NDEF_FORMAT;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_FORMAT_CPLT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01});
}

TEST_F(RwMfcTest, FormatNDef_FormatBlock_Fail) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_NDEF_FORMAT;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_FORMAT_BLOCK;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_FORMAT_CPLT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));

  SendDataRsp({0x01});
}

// ============================================================================
// --- Section 9: Error Handling, Retransmission & Timeout Tests ---
// ============================================================================

TEST_F(RwMfcTest, ProcessTimeout_ResponseEvent) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_TLV;
  rw_cb.cur_retry = RW_MAX_RETRIES;

  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_DETECT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->ndef.status, NFC_STATUS_FAILED);
      }));

  TIMER_LIST_ENT tle = {};
  tle.event = NFC_TTYPE_RW_MFC_RESPONSE;
  rw_mfc_process_timeout(&tle);
}

TEST_F(RwMfcTest, ProcessTimeout_UnknownEvent) {
  InitMfcTag();
  TIMER_LIST_ENT tle = {};
  tle.event = 0x9999;
  rw_mfc_process_timeout(&tle);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

TEST_F(RwMfcTest, ProcessError_Retransmission_Success) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_TLV;
  rw_cb.cur_retry = 0;

  TIMER_LIST_ENT tle = {};
  tle.event = NFC_TTYPE_RW_MFC_RESPONSE;
  rw_mfc_process_timeout(&tle);

  EXPECT_EQ(rw_cb.cur_retry, 1);
}

TEST_F(RwMfcTest, ProcessError_Retransmission_NullCmdBuf) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_DETECT_TLV;
  GKI_freebuf(rw_cb.tcb.mfc.p_cur_cmd_buf);
  rw_cb.tcb.mfc.p_cur_cmd_buf = nullptr;
  rw_cb.cur_retry = 0;

  TIMER_LIST_ENT tle = {};
  tle.event = NFC_TTYPE_RW_MFC_RESPONSE;
  rw_mfc_process_timeout(&tle);

  EXPECT_EQ(rw_cb.cur_retry, 0);
}

TEST_F(RwMfcTest, ProcessError_MaxRetries_AllStates) {
  InitMfcTag();
  TIMER_LIST_ENT tle = {};
  tle.event = NFC_TTYPE_RW_MFC_RESPONSE;

  // 1. RW_MFC_STATE_READ_NDEF
  rw_cb.tcb.mfc.state = RW_MFC_STATE_READ_NDEF;
  rw_cb.cur_retry = RW_MAX_RETRIES;
  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_READ_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));
  rw_mfc_process_timeout(&tle);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);

  // 2. RW_MFC_STATE_UPDATE_NDEF
  rw_cb.tcb.mfc.state = RW_MFC_STATE_UPDATE_NDEF;
  rw_cb.cur_retry = RW_MAX_RETRIES;
  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_WRITE_FAIL_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));
  rw_mfc_process_timeout(&tle);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);

  // 3. RW_MFC_STATE_NDEF_FORMAT
  rw_cb.tcb.mfc.state = RW_MFC_STATE_NDEF_FORMAT;
  rw_cb.cur_retry = RW_MAX_RETRIES;
  EXPECT_CALL(mock_cb_, handler(RW_MFC_NDEF_FORMAT_CPLT_EVT, ::testing::_))
      .WillOnce(::testing::Invoke([](tRW_EVENT event, tRW_DATA* p_data) {
        (void)event;
        EXPECT_EQ(p_data->data.status, NFC_STATUS_FAILED);
      }));
  rw_mfc_process_timeout(&tle);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_IDLE);
}

// ============================================================================
// --- Section 10: Additional Edge Cases & Branch Coverage Tests ---
// ============================================================================

TEST_F(RwMfcTest, WriteNDef_WithMad_SectorSelection_LowerSector) {
  InitMfcTag(RW_MFC_4K_Support);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;

  p_mfc->mifare_ndefsector[2] = true;

  uint8_t data[10] = {1, 2, 3};
  EXPECT_EQ(RW_MfcWriteNDef(sizeof(data), data), NFC_STATUS_OK);
  EXPECT_EQ(p_mfc->next_block.block, 8);
}

TEST_F(RwMfcTest, ConnCback_NotActivated_RawFrame) {
  InitMfcTag();
  rw_cb.tcb.mfc.state = RW_MFC_STATE_NOT_ACTIVATED;

  tNFC_CONN conn_data = {};
  conn_data.data.status = NFC_STATUS_OK;
  std::vector<uint8_t> raw(sizeof(NFC_HDR) + 5, 0);
  conn_data.data.p_data = (NFC_HDR*)raw.data();

  tNFC_CONN_CBACK* p_cback = GetRfConnCback();
  ASSERT_NE(p_cback, nullptr);
  p_cback(NFC_RF_CONN_ID, NFC_DATA_CEVT, &conn_data);
  EXPECT_EQ(rw_cb.tcb.mfc.state, RW_MFC_STATE_NOT_ACTIVATED);
}

TEST_F(RwMfcTest, ReadNDef_4K_Within16BlockSector) {
  InitMfcTag(RW_MFC_4K_Support);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  uint8_t read_buf[200] = {0};
  p_mfc->p_ndef_buffer = read_buf;
  p_mfc->state = RW_MFC_STATE_READ_NDEF;
  p_mfc->substate = RW_MFC_SUBSTATE_READ_BLOCK;
  p_mfc->sector_authentified = 32;
  p_mfc->ndef_status = MFC_NDEF_DETECTED;
  p_mfc->ndef_length = 150;
  p_mfc->ndef_first_block = 128;
  p_mfc->ndef_start_pos = 2;
  p_mfc->work_offset = 1;
  p_mfc->current_block = 128;

  std::vector<uint8_t> b128(16, 0x11);
  SendDataRsp(b128);
  EXPECT_EQ(p_mfc->next_block.block, 129);
}

TEST_F(RwMfcTest, WriteNDef_4K_Within16BlockSector) {
  InitMfcTag(RW_MFC_4K_Support);
  tRW_MFC_CB* p_mfc = &rw_cb.tcb.mfc;
  uint8_t write_buf[500] = {0};
  p_mfc->p_ndef_buffer = write_buf;
  p_mfc->state = RW_MFC_STATE_UPDATE_NDEF;
  p_mfc->substate = RW_MFC_SUBSTATE_WRITE_BLOCK;
  p_mfc->sector_authentified = 32;
  p_mfc->work_offset = 10;
  p_mfc->ndef_length = 500;
  p_mfc->current_block = 128;

  SendDataRsp({0x00});
  EXPECT_EQ(p_mfc->next_block.block, 129);
}

TEST_F(RwMfcTest, FormatNDef_4K_Sector32_TrailerJump) {
  InitMfcTag(RW_MFC_4K_Support);
  rw_cb.tcb.mfc.state = RW_MFC_STATE_NDEF_FORMAT;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_FORMAT_BLOCK;
  rw_cb.tcb.mfc.current_block = 127;
  rw_cb.tcb.mfc.sector_authentified = 31;

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.substate, RW_MFC_SUBSTATE_WAIT_ACK);
  EXPECT_EQ(rw_cb.tcb.mfc.next_block.block, 143);

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.sector_authentified, 32);
}

TEST_F(RwMfcTest, WriteNDef_4K_Sector32_WaitAck_Resume) {
  InitMfcTag(RW_MFC_4K_Support);
  rw_cb.tcb.mfc.state = RW_MFC_STATE_UPDATE_NDEF;
  rw_cb.tcb.mfc.substate = RW_MFC_SUBSTATE_WAIT_ACK;
  rw_cb.tcb.mfc.current_block = 130;
  rw_cb.tcb.mfc.next_block.block = 130;

  SendDataRsp({0x00});
  EXPECT_EQ(rw_cb.tcb.mfc.sector_authentified, 32);
}
