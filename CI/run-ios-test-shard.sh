#!/bin/bash
# Each shard has its own runner, simulator, and mints. Keep execution serial
# inside the runner: competing simulator clones previously caused AX timeouts.
set -euo pipefail

LIVE_PAYMENT_CLASSES=(
  LiveBolt12DescriptionUITests
  LiveCashuRequestRecoveryUITests
  LiveCdkPaymentUITests
  LiveMintTransferUITests
  LiveNutshellPaymentUITests
  LivePendingEcashUITests
)

case "${1:-}" in
  unit)
    TEST_ARGUMENTS=(-only-testing:CashuWalletTests)
    ;;
  ui-lifecycle)
    TEST_ARGUMENTS=(-only-testing:CashuWalletUITests/WalletLifecycleUITests)
    ;;
  ui-settings)
    TEST_ARGUMENTS=(-only-testing:CashuWalletUITests/SettingsUITests)
    ;;
  ui-live-payments)
    TEST_ARGUMENTS=()
    for class in "${LIVE_PAYMENT_CLASSES[@]}"; do
      TEST_ARGUMENTS+=("-only-testing:CashuWalletUITests/$class")
    done
    ;;
  ui-other)
    # Include every other class, including future UI tests, automatically.
    TEST_ARGUMENTS=(-only-testing:CashuWalletUITests
      -skip-testing:CashuWalletUITests/WalletLifecycleUITests
      -skip-testing:CashuWalletUITests/SettingsUITests)
    for class in "${LIVE_PAYMENT_CLASSES[@]}"; do
      TEST_ARGUMENTS+=("-skip-testing:CashuWalletUITests/$class")
    done
    ;;
  *) echo "Unknown iOS test shard: ${1:-missing}" >&2; exit 1 ;;
esac

if [ "$1" != unit ]; then
  TEST_ARGUMENTS+=(-test-timeouts-enabled YES
    -default-test-execution-time-allowance 90
    -maximum-test-execution-time-allowance 360)
fi

# Fast UI shards are prone to simulator accessibility/timing flakes (for example
# a control that is not yet hittable). Re-run only the individual tests that
# fail, up to three attempts; the shard passes if any attempt passes. A test
# that is genuinely broken still fails every attempt, so this masks flakes
# without hiding real regressions.
#
# ui-live-payments is deliberately excluded: its suite already runs for ~20 of
# the 25-minute step budget, and retrying a failing test there overruns the
# step timeout (the job is then cancelled and its diagnostics are never
# uploaded). unit tests are excluded so real regressions are never masked.
case "$1" in
  ui-lifecycle | ui-settings | ui-other)
    TEST_ARGUMENTS+=(-retry-tests-on-failure -test-iterations 3)
    ;;
esac

shopt -s nullglob
TEST_RUNS=("$RUNNER_TEMP"/Products/*.xctestrun)
if [ "${#TEST_RUNS[@]}" -ne 1 ]; then
  echo "Expected exactly one compiled xctestrun file" >&2
  exit 1
fi
xcrun simctl bootstatus "$SIMULATOR_UDID" -b > "$RUNNER_TEMP/simulator-boot.log" 2>&1
xcodebuild test-without-building \
  -xctestrun "${TEST_RUNS[0]}" \
  -destination "platform=iOS Simulator,id=$SIMULATOR_UDID" \
  "${TEST_ARGUMENTS[@]}" \
  -parallel-testing-enabled NO \
  -resultBundlePath "$RUNNER_TEMP/$1.xcresult" \
  2>&1 | tee ios-test-output.log
