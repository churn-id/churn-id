Churn
=====

This folder belongs to Churn, an Android app that gives this router new
IMEIs with every SIM swap: https://github.com/churn-id/churn-id

  factory     IMEI 1 and IMEI 2 as they were when Churn was set up
  card        the ICCID of the card in SIM 2, and the random IMEIs Churn
              gave that card
  version     the version code of the Churn app that gave them, so that
              later versions know which of their settings are in place
  kmwan       GL's kmwan.modem_cpu.disabled before Churn turned GL's
              connection check off for the SIM; an empty line for none
  log_file    the file GL's system log went to before Churn turned that off
  restore.sh  writes the factory IMEIs back, deletes card, writes the
              factory IMEI 1 to /root/esim/imei (below), puts GL's log
              setting back, deletes Churn's zero files, puts GL's
              connection check setting back, removes Churn's firewall rules
              and keep file (below) and, last, deletes this folder
  zeros       a link to /overlay/churn-zeros, where Churn keeps its zero
              files (below)

Churn's firewall rules are in /etc/nftables.d/churn.nft. Over the SIM they
let out only the VPN's own packets, and they send the router's own traffic
through the VPN. They don't cover internet connections over Wi-Fi or the
Ethernet port. GL's connection check, the kernel module kmwan, pings past
them, so Churn turns it off for the SIM with kmwan.modem_cpu.disabled.

GL's system log records every SIM card's ICCID and IMSI and the cells it
used. Churn turns off GL's copy of it in /etc/sys_log, so the log stays in
memory and is gone at power-off. At setup and at every swap Churn also
removes all but the current card from GL's records and puts a random IMEI
in /root/esim/imei, where GL's eSIM manager keeps the IMEI 1 that the
router had when the file was made. At every swap it also overwrites the
free space on the flash. It keeps the zeros it wrote as files in
/overlay/churn-zeros, apart from 512 MB of free space, so that the next
overwrite only has to fill those 512 MB. That folder is outside
/etc, so firmware upgrades don't copy the zero files, and du or grep over
/etc don't read them.

A factory reset deletes this folder, the rules and the zero files. Before
one, and if you stop using Churn, write the factory IMEIs back over SSH:

  sh /etc/churn/restore.sh

The script turns airplane mode on first and works without the app. Once
it has undone everything else, it deletes Churn's keep file and this
folder, so the app treats the router as new.

Firmware upgrades that keep settings keep this folder and the rules,
because Churn lists both in its keep file, /lib/upgrade/keep.d/churn.
GL's upgrades keep only what the files there list, not what
/etc/sysupgrade.conf lists. A downgrade to an earlier firmware can delete
everything a factory reset deletes, so write the factory IMEIs back before
one too.
