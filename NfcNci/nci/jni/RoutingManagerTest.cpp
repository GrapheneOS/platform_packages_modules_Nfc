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
