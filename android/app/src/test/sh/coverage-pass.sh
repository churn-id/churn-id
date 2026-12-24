#!/bin/sh
# Runs a section of a coverage pass (docs/release-tests.md) with the
# coverage build on the phone that adb reaches over Wireless debugging, while
# the phone stays on the router's USB-C cable. Maestro's flows in ../maestro
# tap through the app and check its screens, and the script tells the person
# what only a person can do, such as switching the router on. It puts the
# coverage file and the debug log into FOLDER, ~/coverage by default, for the
# coverage reports. If adb loses the phone while a flow waits, it connects
# again, or asks for the phone's address, and repeats the flow.
#
# From the android/ folder of the pass's worktree:
#   sh app/src/test/sh/coverage-pass.sh 2 [FOLDER]
# So far it runs section 2, the router tests.

set -eu
here=$(cd "$(dirname "$0")" && pwd)
flows=$here/../maestro
android=$(cd "$here/../../../.." && pwd)
section=${1:-}
out=${2:-$HOME/coverage}
router=192.168.8.1
stage=start

# Maestro sends nothing anywhere: no analytics and no check for updates.
export MAESTRO_CLI_NO_ANALYTICS=1 MAESTRO_DISABLE_UPDATE_CHECK=true

fail() {
	printf '\n%s\n' "$1" >&2
	exit 1
}

say() { printf '\n%s\n' "$1"; }

# Says where the section stopped, if it did.
stopped() {
	status=$?
	[ "$status" -eq 0 ] || printf '\nSection %s stopped at: %s\n' "$section" "$stage" >&2
}

# Tells the person what to do, and waits for Enter.
do_this() {
	printf '\n%s\nPress Enter once done. ' "$1"
	read -r _
}

# Asks the person a question, and is true for yes.
yes_to() {
	printf '\n%s [y/n] ' "$1"
	read -r answer
	case $answer in
	[yY]*) ;;
	*) return 1 ;;
	esac
}

# Runs the flow $1 with the rest of the arguments, such as -e NAME=value.
flow() {
	file=$1
	shift
	stage=$file
	maestro --device "$ANDROID_SERIAL" test "$@" "$flows/$file"
}

phone_there() { [ "$(adb get-state 2> /dev/null)" = device ]; }

# Runs the flow $1, which only waits for the app and checks its screen, as
# flow does, and again each time adb lost the phone during it, as when the
# phone's Wi-Fi drops, once adb reaches the phone again.
wait_for() {
	until flow "$@"; do
		! phone_there || return 1
		say "adb lost the phone."
		adb disconnect "$ANDROID_SERIAL" > /dev/null 2>&1 || true
		adb connect "$ANDROID_SERIAL" > /dev/null 2>&1 || true
		until phone_there; do
			printf '\nWith the phone on the computer'\''s Wi-Fi and Wireless debugging on, type the address and port that Wireless debugging shows: '
			read -r ANDROID_SERIAL
			adb connect "$ANDROID_SERIAL" > /dev/null 2>&1 || true
		done
	done
}

# Puts the app's coverage files and debug log into $out, under the name
# $1 for the log. The coverage build is a debug build, so run-as can read
# the app's files.
take_files() {
	mkdir -p "$out"
	names=$(adb exec-out run-as id.churn ls files | grep -x 'churn-coverage-[0-9a-f]\{8\}\.txt') ||
		fail "The app has no coverage file."
	for name in $names; do
		adb exec-out run-as id.churn cat "files/$name" > "$out/$name"
	done
	adb exec-out run-as id.churn cat files/debug-log.txt > "$out/$1"
	say "The coverage file and the debug log are in $out."
}

router_tests() {
	trap stopped EXIT
	do_this "Section 2, the router tests, at home. The router is on, its card \
taken out while it was off, both trays are empty, no profile is enabled on \
the built-in eSIM, airplane mode is on and a WireGuard VPN is set up. The \
phone is on the router's USB-C cable, with a screen timeout of 5 minutes or \
more, and the RF meter is next to the router (B8). The script installs the \
coverage build anew, which deletes the app's data."
	# The fingerprints of the router's keys, for the app's key screen to show
	# one of, as a regex: ssh-keygen prints them in Base64, whose + is a
	# regex's too.
	fingerprints=$(ssh-keyscan -q "$router" | ssh-keygen -lf - | awk '{ print $2 }' |
		sed 's/+/\\+/g' | paste -sd '|' -)
	[ -n "$fingerprints" ] || fail "The computer doesn't reach the router at $router over SSH."
	stage=install
	sh "$android/install-coverage.sh"
	printf '\nThe SHA-256 that the draft release'\''s notes give for the coverage build, or nothing to skip the check: '
	read -r sha256

	say "Churn opens on the phone. Type the router's admin password on the Connect screen and tap Connect."
	adb shell am start -n id.churn/.MainActivity > /dev/null
	flow connect.yaml -e "FINGERPRINTS=$fingerprints"
	if [ -n "$sha256" ]; then
		flow about.yaml -e "SHA256=$sha256"
	fi

	say "The dry run, then the removal and clearing tests."
	flow start-test.yaml -e "ITEM=Dry run" -e "START=Start the dry run"
	wait_for test-done.yaml -e TIMEOUT=1800000 -e "PASSED=The dry run passed."
	flow back.yaml
	flow start-test.yaml -e "ITEM=Removal and clearing" -e "START=Start the removal test"
	# Its first clearing alone has taken up to 6 minutes.
	wait_for test-done.yaml -e TIMEOUT=3600000 -e "PASSED=The removal test passed."
	flow back.yaml

	say "The power cycle test, which shuts the router down twice."
	flow start-test.yaml -e "ITEM=Power cycles" -e "START=Start the power cycle test"
	wait_for waiting.yaml
	seen=
	for power_on in 1 2; do
		do_this "Once the router's screen is off, switch the router on and \
watch the RF meter. Once the router's start-up progress bar is gone, pull \
the cable out of the phone and plug it in again (C6). Wait for the power \
cycle test to show its progress bar again."
		yes_to "Did the RF meter show nothing at that power-on (B8)?" || seen="$seen $power_on"
		flow went-on.yaml
		if [ "$power_on" = 1 ]; then
			wait_for waiting.yaml
		else
			wait_for test-done.yaml -e TIMEOUT=1800000 -e "PASSED=The power cycle test passed."
		fi
	done
	flow back.yaml

	flow share.yaml
	take_files churn-debug-log-section-2.txt

	say "Over SSH, restore.sh, as README.txt in Churn's folder says to do \
without the app (F12). ssh asks for the admin password unless the router has \
your key."
	stage=restore.sh
	output=$(ssh "root@$router" sh /etc/churn/restore.sh)
	printf '%s\n' "$output"
	case $(printf '%s\n' "$output" | tail -n 1) in
	"The factory IMEIs are back:"*"Airplane mode is on.") ;;
	*) fail "restore.sh's last line isn't the one F12 expects." ;;
	esac

	if [ -n "$seen" ]; then
		say "Section 2 is done, but the RF meter showed something at power-on$seen (B8)."
	else
		say "Section 2 passed, and the RF meter showed nothing at either power-on (B8)."
	fi
}

for command in adb maestro ssh ssh-keyscan ssh-keygen; do
	command -v "$command" > /dev/null || fail "It needs $command."
done
# adb and Maestro reach the phone by its serial, which for a phone that adb
# connect reached is its address.
ANDROID_SERIAL=${ANDROID_SERIAL:-$(adb get-serialno 2> /dev/null || true)}
export ANDROID_SERIAL
phone_there || fail "adb has to reach the phone: adb devices lists it once, or ANDROID_SERIAL names it."
case $section in
2) router_tests ;;
*) fail "Usage: $0 2 [FOLDER]. So far it runs section 2, the router tests." ;;
esac
