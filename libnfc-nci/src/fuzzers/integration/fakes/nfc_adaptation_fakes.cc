#include "NfcAdaptation.h"

uint8_t appl_dta_mode_flag = 0;
unsigned int t5t_mute_legacy = 0;
bool nfc_nci_reset_keep_cfg_enabled = false;
uint8_t nfc_nci_reset_type = 0x00;
bool nfa_ee_route_debounce_timer = true;
std::vector<uint8_t> t4tNfceeAidBuf = {};

std::weak_ptr<NfcAdaptation> NfcAdaptation::mpInstance;

std::shared_ptr<NfcAdaptation> NfcAdaptation::GetInstance() {
  // If valid instance exists return it
  std::shared_ptr adapter = mpInstance.lock();
  if (adapter) {
    return adapter;
  }
  // Else create new object and return it.
  adapter = std::shared_ptr<NfcAdaptation>(new NfcAdaptation());
  mpInstance = adapter;
  return adapter;
}

void NfcAdaptation::GetVendorConfigs(std::map<std::string, ConfigValue>&) {}

NfcAdaptation::NfcAdaptation() {}
NfcAdaptation::~NfcAdaptation() {}

void NfcAdaptation::InitializeHalDeviceContext() {}

class NfcHalDeathRecipient : public virtual android::RefBase {};

ThreadCondVar::ThreadCondVar() {}
ThreadCondVar::~ThreadCondVar() {}
ThreadMutex::~ThreadMutex() {}
ThreadMutex::ThreadMutex() {}
