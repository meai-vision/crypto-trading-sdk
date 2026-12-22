#!/usr/bin/env bash
# The soak run on Binance's test network.
#   soak/run.sh check   reads the account and the event stream, places nothing (default)
#   soak/run.sh trade   runs the cycles: places and cancels orders with play money; Ctrl+C ends it
# The jars are copied out of target/, so that rebuilding does not change a run under way.
set -euo pipefail

mode=${1:-check}
repo=$(cd "$(dirname "$0")/.." && pwd)
home=${SOAK_HOME:-$HOME/.local/share/tradex/soak}
keys=${BINANCE_TESTNET_ENV:-$HOME/.config/tradex/binance-testnet.env}
export JAVA_HOME=${JAVA_HOME:-$HOME/.jdks/ms-21.0.12}

set -a
# shellcheck disable=SC1090
. "$keys"
set +a

cd "$repo"
mvn -q -DskipTests package dependency:copy-dependencies -DincludeScope=runtime -pl soak -am

mkdir -p "$home"
lib="$home/lib-$(date +%Y%m%d-%H%M%S)"
mkdir "$lib"
cp soak/target/dependency/*.jar soak/target/soak-*.jar "$lib"

# one run at a time: two would sell each other's coins. The lock lives as long as the program.
exec 9>"$home/lock"
if ! flock -n 9; then
  echo "A run is already under way. End it first: Ctrl+C in its terminal, or" >&2
  echo "  pkill -INT -f SoakMain" >&2
  exit 1
fi
exec "$JAVA_HOME/bin/java" -Xmx256m -cp "$lib/*" com.meaivision.trading.soak.SoakMain "$mode" "$home"
