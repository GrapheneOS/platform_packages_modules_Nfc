#include <gmock/gmock.h>
#include <gtest/gtest.h>
#include <vector>
#include <map>

#define private public
#include "RoutingManager.h"
#undef private

#include "nfc_config.h"

class RoutingManagerTest : public ::testing::Test {
 protected:
  void SetUp() override {
    // RoutingManager is a singleton, it might already be initialized.
  }
};

TEST_F(RoutingManagerTest, TestMaxPollingWaitTimeInitialization) {
  RoutingManager& routingManager = RoutingManager::getInstance();

  // Verify that mMaxPollingWaitTime is initialized to the config value or default
  unsigned expectedTimeout = NfcConfig::getUnsigned(NAME_MAX_POLLING_WAIT_TIME, 5000);
  EXPECT_EQ(routingManager.mMaxPollingWaitTime, expectedTimeout);
}

TEST_F(RoutingManagerTest, TestCheckUiccListenConfigNeededOverflow) {
  RoutingManager& routingManager = RoutingManager::getInstance();
  routingManager.mNfceeListenConfig.nb_config = 0;

  for (int i = 0; i < NFA_EE_MAX_EE_SUPPORTED; i++) {
    EXPECT_TRUE(routingManager.checkUiccListenConfigNeeded(0x400 + i, 0x01));
  }
  EXPECT_EQ(routingManager.mNfceeListenConfig.nb_config, NFA_EE_MAX_EE_SUPPORTED);

  // Attempting to add beyond max capacity should return false and prevent overflow
  EXPECT_FALSE(routingManager.checkUiccListenConfigNeeded(0x400 + NFA_EE_MAX_EE_SUPPORTED, 0x01));
  EXPECT_EQ(routingManager.mNfceeListenConfig.nb_config, NFA_EE_MAX_EE_SUPPORTED);
}

TEST_F(RoutingManagerTest, TestUpdateEeTechRouteSettingClampsExcessiveNumEe) {
  RoutingManager& routingManager = RoutingManager::getInstance();
  const size_t maxEe = sizeof(routingManager.mEeInfo.ee_disc_info) /
                       sizeof(routingManager.mEeInfo.ee_disc_info[0]);

  // Set num_ee larger than max capacity
  routingManager.mEeInfo.num_ee = maxEe + 2;
  for (size_t i = 0; i < maxEe; i++) {
    routingManager.mEeInfo.ee_disc_info[i].ee_handle = 0x401 + i;
    routingManager.mEeInfo.ee_disc_info[i].la_protocol = 1;
    routingManager.mEeInfo.ee_disc_info[i].lb_protocol = 1;
    routingManager.mEeInfo.ee_disc_info[i].lf_protocol = 1;
    routingManager.mEeInfo.ee_disc_info[i].lbp_protocol = 0;
  }

  EXPECT_NO_FATAL_FAILURE(routingManager.updateEeTechRouteSetting());
}

TEST_F(RoutingManagerTest, TestNfaEeCallbackDiscoverReqClampsExcessiveNumEe) {
  RoutingManager& routingManager = RoutingManager::getInstance();
  routingManager.mDeinitializing = true;

  tNFA_EE_CBACK_DATA eventData = {};
  const size_t maxEe = sizeof(eventData.discover_req.ee_disc_info) /
                       sizeof(eventData.discover_req.ee_disc_info[0]);

  // Provide num_ee greater than capacity to verify count clamping
  eventData.discover_req.num_ee = maxEe + 2;
  for (size_t i = 0; i < maxEe; i++) {
    eventData.discover_req.ee_disc_info[i].ee_handle = 0x401 + i;
    eventData.discover_req.ee_disc_info[i].la_protocol = 1;
    eventData.discover_req.ee_disc_info[i].lb_protocol = 1;
    eventData.discover_req.ee_disc_info[i].lf_protocol = 1;
  }

  EXPECT_NO_FATAL_FAILURE(
      RoutingManager::nfaEeCallback(NFA_EE_DISCOVER_REQ_EVT, &eventData));
  EXPECT_EQ(routingManager.mEeInfo.num_ee, maxEe + 2);
}
