#!/bin/sh
# Churn: writes the router's factory IMEIs back, from /etc/churn/factory,
# deletes Churn's record of the card in SIM 2, gives GL's eSIM manager the
# factory IMEI 1 back as its own IMEI, puts back GL's setting for
# saving the system log, deletes Churn's zero files, puts back GL's setting
# for its connection check over the SIM, removes Churn's firewall rules
# and its keep file for firmware upgrades and, last, deletes /etc/churn/
# itself, so that the app treats the router as new.
# Run it before a factory reset, or to stop using Churn:
#   sh /etc/churn/restore.sh
# It turns airplane mode on first; turn it off when you want to go online.

DIR=/etc/churn
FIREWALL=/etc/nftables.d/churn.nft
KEEP=/lib/upgrade/keep.d/churn
ESIM_IMEI=/root/esim/imei

fail() {
	echo "$1" >&2
	exit 1
}

at() {
	gl_modem -B cpu AT "$1" </dev/null 2>&1
}

write() {  # $1 = item, $2 = IMEI; reads it back
	at "AT+EGMR=1,$1,\"$2\"" | grep -q '^OK' && at "AT+EGMR=0,$1" | grep -q "\"$2\""
}

# The same lock as the app's modem commands.
exec 9>/var/lock/churn.lock && flock 9 || fail "Can't take Churn's lock."

{ read -r imei1 && read -r imei2; } < "$DIR/factory" || fail "Can't read $DIR/factory."
for imei in "$imei1" "$imei2"; do
	case "$imei" in
		[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]) ;;
		*) fail "$DIR/factory doesn't hold two IMEIs." ;;
	esac
done

# The radio stays off while the IMEIs change.
uci set glconfig.general.airplane_mode=1 && uci commit glconfig || fail "Can't turn airplane mode on."
# GL's cellular manager turns the radio off right after airplane mode is set.
tries=0
until at 'AT+CFUN?' | grep -q 'CFUN: 4'; do
	tries=$((tries + 1))
	[ "$tries" -le 15 ] || fail "The radio didn't turn off, so the IMEIs are unchanged."
	sleep 2
done

write 7 "$imei1" || fail "Writing IMEI 1 failed."
write 11 "$imei2" || fail "Writing IMEI 2 failed."
# Without it, a reboot soon after the write brings the earlier IMEIs back.
at 'AT+QPRTPARA=1' | grep -q '^OK' || fail "The IMEIs are written but not saved, so a reboot may undo them."

# The record gives the card in SIM 2 IMEIs the router no longer has.
rm -f "$DIR/card" || fail "The factory IMEIs are back, but deleting $DIR/card failed."

# GL's eSIM manager keeps an IMEI of its own, which the app makes a random
# one at every clearing. It gets the factory IMEI 1 back, which GL kept
# there before Churn, as GL writes it, without a line break, through a copy
# that keeps the file's mode, owner and group.
if [ -e "$ESIM_IMEI" ]; then
	cp -p "$ESIM_IMEI" "$ESIM_IMEI.new" && printf '%s' "$imei1" > "$ESIM_IMEI.new" &&
		mv "$ESIM_IMEI.new" "$ESIM_IMEI" ||
		fail "The factory IMEIs are back, but writing IMEI 1 to $ESIM_IMEI failed."
fi

# GL's system log goes back to the flash file it went to before Churn turned
# that off.
if [ -s "$DIR/log_file" ]; then
	read -r log_file < "$DIR/log_file" &&
		uci set "system.@system[0].log_file=$log_file" && uci commit system && /etc/init.d/log reload ||
		fail "The factory IMEIs are back, but putting back GL's setting for saving the system log failed."
	rm -f "$DIR/log_file"
fi

# A free-space overwrite that outlived the app's connection may still be
# filling the flash. It holds this lock until it has ended.
exec 8>/var/lock/churn-overwrite.lock && flock 8 ||
	fail "The factory IMEIs are back, but waiting for Churn's overwrite of the free space failed."

# The zero files that take most of the flash's free space between
# clearings, the link to them, and fill files and folders of the journal's
# turnover left by a clearing that stopped.
rm -rf /overlay/churn-zeros /overlay/churn-fill.* /overlay/churn-turnover "$DIR/zeros" ||
	fail "The factory IMEIs are back, but deleting Churn's zero files in /overlay/churn-zeros failed."

# GL's connection check pings past Churn's firewall rules, so Churn turned
# it off for the SIM. Like the rules, it goes back as GL had it late, so
# that a restore that stops earlier keeps it off. Airplane mode keeps the
# SIM's interface down, and kmwan, the module that pings, takes up the
# setting once the interface comes up again (inferred).
if [ -s "$DIR/kmwan" ]; then
	read -r disabled < "$DIR/kmwan"
	if [ -n "$disabled" ]; then
		uci set "kmwan.modem_cpu.disabled=$disabled"
	else
		uci -q delete kmwan.modem_cpu.disabled || true
	fi && uci commit kmwan ||
		fail "The factory IMEIs are back, but putting back GL's setting for its connection check failed."
	rm -f "$DIR/kmwan"
fi

# The firewall rules go after everything but the folder, so that a restore
# that stops earlier keeps them.
# Airplane mode is on, so nothing goes out over the SIM once they are gone.
# Without the file, GL's firewall no longer loads them. A reload of it would
# empty Churn's chains but keep them, so they are deleted here instead.
rm -f "$FIREWALL" || fail "The factory IMEIs are back, but removing Churn's firewall rules failed."
for chain in churn_sim churn_route churn_dns; do
	if nft list chain inet fw4 "$chain" >/dev/null 2>&1; then
		nft delete chain inet fw4 "$chain" ||
			fail "The factory IMEIs are back, but removing Churn's firewall rules failed."
	fi
done

# The folder goes last, so that a restore that stops earlier can run again.
# Without it, the app treats the router as new. Just before it goes the keep
# file, which has firmware upgrades keep the folder and the rules, and the
# lines in /etc/sysupgrade.conf that earlier versions of the app added for
# the same. Deleting this script doesn't stop it: the shell keeps reading it
# from the file it opened.
rm -f "$KEEP" || fail "The factory IMEIs are back, but deleting $KEEP failed."
sed -i -e '/^\/etc\/churn\/$/d' -e '/^\/etc\/nftables\.d\/churn\.nft$/d' /etc/sysupgrade.conf ||
	fail "The factory IMEIs are back, but /etc/sysupgrade.conf still lists $DIR/ or $FIREWALL."
rm -rf "$DIR" || fail "The factory IMEIs are back, but deleting $DIR failed."
echo "The factory IMEIs are back: IMEI 1 $imei1, IMEI 2 $imei2. GL's settings for saving the system log and for its connection check are as before. Churn's zero files, firewall rules and folder are removed. Airplane mode is on."
