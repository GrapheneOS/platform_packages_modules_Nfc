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
