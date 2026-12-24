# Release tests

Before each release, we run the app on a Mudi 7 and a phone as a user
does, to check that it does what [README.md](../README.md) and
[design.md](design.md) say. [router-tests.md](router-tests.md) lists the
claims Churn relies on, each with the test that is to confirm it. This
document puts the tests that need a person in the order a release runs
them, with the release build, and the app's own tests where they help.
Each step names the claims it checks by their IDs, such as W3, and
router-tests.md says what each check takes.

## Full and short runs

A full run comes before the first release, and before any release that
changes a swap step, a command the app sends to the router, `restore.sh`,
Churn's firewall rules or the clearing of the SIM history. It begins at
home and ends at a place that doesn't matter (rule 1), with five swaps
and the removal.

Any other release, such as one that only changes texts or updates a
library, gets a short run: the upgrade (section 1), one swap that puts a
test card in as a travel card and goes online as section 4 describes, and
section 6. A firmware that `TESTED_PLATFORMS` in `Checks.kt` doesn't list
yet goes through router-tests.md's "New firmware" first.

## Coverage pass

Before the first release, and after big changes rather than at every
release, a coverage pass comes before the full run, to show the code that
no step reaches. It is a full run of its own with the coverage build
([CONTRIBUTING.md](../CONTRIBUTING.md#building)), which counts the code
that runs, in place of both the release build and the debug build. It
skips section 1, which from the second release on runs before the pass,
and in section 3, step 4's check that the menu has none of the debug
build's tests.

The pass and the run after it test the same commit: the one that the draft
release names, which the Release workflow made first
([CONTRIBUTING.md](../CONTRIBUTING.md#releases)). Build the coverage build
in a fresh worktree of that commit, so that no change or leftover in your
own checkout gets into it. From your checkout,
with the JDK set as [CONTRIBUTING.md](../CONTRIBUTING.md#building) says:

```sh
git worktree add ~/churn-pass <commit>
cp android/local.properties ~/churn-pass/android/  # if you have one
cd ~/churn-pass/android
./gradlew assembleDebug -Pcoverage
```

The app keeps adding to its coverage file until its data is deleted, so the
pass begins with the coverage build freshly installed: first uninstall the
app if the phone has it, without keeping its data. Then check that the app
is CI's build of the commit: About, in its menu, shows the SHA-256 of its
APK's files apart from `META-INF`, where signing can put files that differ
from computer to computer. The draft release's notes give the SHA-256 of
CI's coverage build of the commit. If the two differ, find out why before
the pass.

Each switch between builds still uninstalls the app and installs the
coverage build again, since the steps after it expect the app's data to
be gone. Before the uninstall, share the coverage file from Share
coverage in the menu, along with the debug log, and share it once more at
the end of the run.

A script runs section 2 of the pass, the router tests:
`android/app/src/test/sh/coverage-pass.sh` installs the coverage build anew,
as `android/install-coverage.sh` does, and taps through the app with the
[Maestro](https://docs.maestro.dev) flows in `android/app/src/test/maestro/`,
which check what each screen shows. On the computer, it tells you what only
you can do, such as typing the router's admin password, which Maestro would
keep in its logs, and switching the router on. At the end it puts the
coverage file into the reports' folder, `~/coverage` unless you give it
another, with the debug log next to it, which the zip leaves out, and runs
`restore.sh` over SSH. It turns Maestro's analytics and update check off.
Maestro installs two apps of its own on the phone, which drive its screen.
The phone stays on the router's cable, so adb reaches it over Wireless
debugging, in Developer options, on a Wi-Fi network of the computer's own.
With adb from the SDK's platform-tools, which Android Studio keeps in
`~/Android/Sdk`, and the address and port that Wireless debugging shows:

```sh
nmcli device wifi hotspot ssid churn-pass password <password>
export PATH="$HOME/Android/Sdk/platform-tools:$PATH"
adb connect <address:port>
cd ~/churn-pass/android
sh app/src/test/sh/coverage-pass.sh 2
```

If the phone refuses the connection, pair the computer first with
`adb pair` and the address, port and code of Pair device with pairing code.
If adb loses the phone while a flow waits, as when the phone's Wi-Fi drops,
the script connects again, or asks for the address that Wireless debugging
shows then, and repeats the flow. The phone's Wi-Fi sends while adb talks to
it, which the script avoids while you switch the router on. Check once, with
Wireless debugging on, what the RF meter shows of the phone alone.

For the reports, put the files that the run shared into one folder, such as
`~/coverage`, with their names, which begin with `churn-coverage-` and end
in `.txt`. Then run this from the worktree's `android/`:

```sh
./gradlew coverageReport coverageReportWithUnitTests \
  -Pcoverage="$HOME/coverage"
```

`coverageReport` shows the code that the run reached.
`coverageReportWithUnitTests` adds the unit tests' counts, so that what it
shows as missed is code that no test reaches, and the code that it alone
shows as reached only ever runs against the unit tests' simulated router.
Each report is a folder in `android/app/build/reports/jacoco/`, which opens
at `html/index.html`. Zip both folders along with the files that the run
shared, and attach the zip to the run's issue; the release gets it too
(Results). The files hold nothing but JaCoCo's counts, and with them anyone
can make the reports of the commit again. Then
`git worktree remove ~/churn-pass` deletes the worktree.

JaCoCo matches the counts to the classes by their checksums, so the reports
need the classes as the coverage build compiled them: from its worktree,
with the same JDK. A class compiled differently shows as not run, and
Gradle warns that the execution data doesn't match it. With the JDK set in
Gradle's own `gradle.properties`, the build and the reports use the same
one.

## What you need

- The release build: the signed APK of the commit to be released, from
  the draft release that the Release workflow made
  ([CONTRIBUTING.md](../CONTRIBUTING.md#releases)). For a full run, also
  the debug build of the same commit, from `./gradlew assembleDebug`. A
  coverage pass needs only the coverage build, from a worktree of the
  draft's commit ([Coverage pass](#coverage-pass)).
- For the upgrade, the phone with the previous release, installed from an
  APK signed with the same key, and its data.
- A Mudi 7 with a firmware that `TESTED_PLATFORMS` lists, with GL's
  scheduled reboot and "Power On with Charger" off, a WireGuard VPN set
  up, and the VPN's configuration file.
- A phone with GrapheneOS, and a computer with Linux, connected to the
  router by cable (rule 4), for SSH, GL's web interface, websites and the
  debug logs.
- Two test cards with data: a normal SIM card and an eSIM adapter card
  with one profile, which you can disable and enable again. The run ties
  them to each other, so they are for testing only.
- For a full run, an RF meter and GL's pre-installed profile on the
  built-in eSIM.

A run swaps out the card in the router, which ends its use unless it is
a place card, so start a run once you're done with that card. A full run
deletes the app's data more than once, place cards included, so run it
on a phone whose place cards you don't rely on.

Note the app's version and commit, the phone's model and GrapheneOS
version, and the versions of the GL firmware and the modem. Keep the debug
log on throughout: debug builds, the coverage build included, start with
it on, and in the release build, turn it on in the app's menu right after
each install.

The two builds are signed with different keys, so either replaces the
other only after an uninstall, which deletes the app's data. To switch
builds, share the debug log, uninstall the app and install the other
build. After installing the release build, turn the debug log on.

A router switched on with the cable already in doesn't show up on the
phone (C6). After each power-on, plug the cable in once the router's
screen no longer shows its start-up progress bar, and if the app hasn't
connected 10 s later, pull the cable and plug it in again.

## 1. Upgrade

From the second release on, where the router may be on with its card.
The phone starts the run with the previous release and its data, as the
last run left it (Results). If the phone no longer has them, uninstall
the app, install the previous release's APK from its GitHub release, and
connect, so that it saves the router's key and the password. The router
screen then lists no place cards, so step 2 can't check them.

1. Install the release build over the previous release, which keeps the
   app's data.
2. Connect: the app asks for neither the router's key nor the password,
   and the router screen still lists the place cards.
3. Router checks pass or don't apply, F1's and F2's included: connecting
   rewrites `README.txt` and `restore.sh` in Churn's folder and Churn's
   keep file where this version's differ (design.md, section 5).

## 2. Router tests

In a full run, at home, with the router's card taken out while the router
was off, both trays empty and no profile enabled on the built-in eSIM, as
tiers 2 and 3 require:

1. Switch to the debug build, connect, and set the router up if it isn't.
2. Run the dry run, the removal and clearing tests and the power cycle
   test, with the RF meter next to the router (B8), in the order of the
   menu, as router-tests.md describes.
3. Over SSH from the computer, run `sh /etc/churn/restore.sh`, as
   `README.txt` in Churn's folder says to do without the app. Its last line
   begins with "The factory IMEIs are back:" and ends with "Airplane mode
   is on." (F12).

## 3. First use

In a full run, still at home, switch to the release build, which then
meets the router as a new one:

1. The intro shows the legal notice and the rules. Rules, on the Connect
   and router screens, shows them again later.
2. With Churn's Network permission off, Connect fails with a message that
   asks for the permission (C4). Turn it on again.
3. The router's key shows with a fingerprint that
   `ssh-keyscan 192.168.8.1 | ssh-keygen -lf -` on the computer also
   prints.
4. The setup screen shows the factory IMEIs with no warning. Once the
   router is set up, the router screen names them as the factory IMEIs,
   its menu has none of the debug build's tests, and Router checks pass
   or don't apply.
5. Turn GL's scheduled reboot on and tap Refresh: the router screen says
   that a swap needs it off, and its swap button is off. Turn it off
   again, delete the VPN and tap Refresh: the same for the VPN. Set the
   VPN up again from its configuration file. Then turn the router's Wi-Fi
   on in GL's web interface and tap Refresh: the router screen warns that
   it is on, and its swap button stays on (U12, U13). Turn Wi-Fi off again
   on the router's screen and tap Refresh: the warning is gone.
6. Forget this router: the next connection shows the key again and asks
   for the password. Type a wrong one first: the app says that the router
   refused it. Then type the right one.
7. With the password saved, plug the cable in on the Connect screen: the
   app connects by itself, once (C6). Swap 5 plugs it in there a second
   time, soon after a power-on.

## 4. Swaps

In a full run, at a place that doesn't matter (rule 1), with the RF meter
next to the router throughout. The swaps break rules on purpose, to see
what the app does then: they follow one another at one place (rule 7),
use the SIM 1 tray and the built-in eSIM (rule 6), and keep cards that
step 4 says to destroy (rule 8). That is one more reason the test cards
are for testing only. Steps 1 and 3 list what they did, and Router checks
pass or don't apply at every connection, but for D22 from swap 1's step 7
until swap 2's step 3. On the meter:

- nothing while the router shuts down (B7);
- only the built-in eSIM's short bursts when the router is switched on at
  step 2 (B10), with a normal SIM card (B12) or an adapter card (B11) in
  the tray;
- nothing during step 3 (S4, B11, B13), including the first swap's
  reloads for the Enhanced Kill Switch and Churn's firewall rules
  (K8, D19) and its restart of GL's connection check (D23);
- and the card registering when the router is switched on at step 4 (B9).

### Going online

To go online at step 4, switch the router on and turn airplane mode off
on its screen. Each time the run goes online:

- The tunnel comes up and the clock syncs (D16), and GL shows the
  cellular connection as connected (D17).
- The computer loads a website, and a lookup of a made-up name gets the
  answer that the name doesn't exist (D3).
- The router screen names the card (W7), with no warning.

At the first swap of a run, also:

- With the tunnel's own Kill Switch off and the tunnel disconnected in
  GL's web interface, no website loads (K9), and the lookup gets no
  answer (D3). Connect the tunnel again.
- After a reboot from GL's web interface, the tunnel comes up again and
  the clock syncs (D16).

### Swap 1: the first swap, a normal SIM card as a travel card

1. With both trays empty and airplane mode on, enable GL's pre-installed
   profile on the built-in eSIM in GL's web interface. Tap Refresh: the
   router screen warns about the profile. The Enhanced Kill Switch is off,
   since deleting the VPN in First use turned it off, so step 3 turns it
   on (K8).
2. Swap the SIM card. Step 1 says that steps 1 to 3 may run at home or at
   work, as the router has its factory IMEIs (W5). Lock the phone on step
   1's screen and unlock it a minute later. Tick that "Power On with
   Charger" is off and tap Start: the step lists that it is waiting for
   the router on the cable, as Android ended the app's connection during
   the lock, then connects anew (C9), disables the profile (E6) and shuts
   the router down. Step 2 shows only once the router has left the cable,
   and step 1's lines say how many seconds after the shutdown it did.
3. Put the normal SIM card into the empty SIM 2 tray (W6), switch the
   router on and plug the cable in with the app open: it goes on to step 3
   by itself.
4. Answer step 3's question a minute after it shows, with Travel card
   (W1). The card answers as the eSIM does (E10), and the first clearing
   takes a few minutes. Lock the phone as soon as step 3 lists that it is
   clearing the SIM history, and unlock it five minutes later: the step
   has gone on (C8).
5. Step 4 asks to destroy no card, since no card was recorded before the
   swap. Tap Done and switch to the debug build. Switch the router on,
   connect, and run the leak watch (D9, D11, D16, D21, U10), which stands
   in for step 4: turn airplane mode off on the router's screen when it
   asks.
6. Switch back to the release build and connect. Its new data gets a copy
   of the factory IMEIs only with the next pair it writes, at swap 2, in
   time for section 5. Then make the checks under "Going online".
7. Turn the Enhanced Kill Switch off in GL's web interface. Over SSH,
   delete Churn's firewall rules, turn GL's connection check back on for
   the SIM and have GL save its system log on the flash again:

   ```sh
   rm /etc/nftables.d/churn.nft && fw4 reload
   uci set kmwan.modem_cpu.disabled=0 && uci commit kmwan
   /etc/init.d/kmwan restart
   uci set system.@system[0].log_file=/etc/sys_log && uci commit system
   /etc/init.d/log reload
   ```

   Tap Refresh: the router screen warns about all four and offers no fix.
   For the first three it says to swap to a new card, and for the log that
   the next swap turns it off. Router checks report D22 as failed, since
   the check can't tell your command from GL.
8. Over SSH, make the router's record say that a newer version of Churn
   ran the last swap:

   ```sh
   cp /etc/churn/version /tmp/ && echo 999999 > /etc/churn/version
   ```

   Tap Refresh: the Connect screen says to update Churn. Put the record
   back with `mv /tmp/version /etc/churn/` and connect: the router screen
   shows step 7's warnings again.

### Swap 2: the adapter card as a new place card

1. With the normal SIM card online, swap the SIM card. Step 1 no longer
   mentions home and work (W5).
2. At step 2, take the normal SIM card out and put the adapter card in.
   Stop the app in Android's settings and open it again: it shows step 2
   (C10). Tap Continue with the cable out: step 3 lists that it is waiting
   for the router on the cable. Switch the router on and plug the cable in
   within 5 minutes: the step goes on.
3. While step 3 waits for the router to finish starting, pull down the
   notification shade and tap Churn's notification: the step's lines keep
   coming (C12). Answer step 3's question with Place card. Step 3 lists
   that it turned the Enhanced Kill Switch on, added Churn's firewall
   rules and turned GL's connection check off. The clearing takes under a
   minute and a half (H16).
4. Step 4 asks to destroy the normal SIM card, which you keep for the
   tests (W4), and says to switch the router on only at the place card's
   place. Go online.
5. The router screen names the place card by the last four digits of its
   ICCID, and by its name once you give it one there (W7), and none of
   swap 1's warnings is left. Note its IMEIs.
6. Uninstall the app, keeping its data, and install it again: the router
   screen still lists the place card, and the app connects without asking
   for the password (C7).

### Swap 3: the normal SIM card again, and step 3's stops

1. Swap the SIM card. At step 2, take the adapter card out, leave the tray
   empty and switch the router on: step 3 stops with slot 2 back on the
   built-in eSIM, clears nothing and shuts the router down (W8).
2. Once the router is off, put the normal SIM card into the SIM 1 tray and
   switch the router on, which makes the card register (B14). Tap Try
   again: step 3 stops at the card before it changes anything (B15), and
   shuts the router down.
3. Once the router is off, move the card into the SIM 2 tray, switch the
   router on and tap Try again. While step 3 waits for the router to
   finish starting, pull the cable out: the app says at once that the
   router left the cable (C5). Plug it in again and tap Try again.
4. Cancel at step 3's question, and then cancel the swap at step 2.
   Switch the router on: the meter shows only the eSIM's short bursts
   (W2), and the router screen says that the card in SIM 2 is off (W7).
5. Swap the SIM card again, leaving the card in the tray at step 2, and
   answer step 3's question with Travel card. Pull the cable out as soon as
   "Slot 2 is back on the SIM 2 tray." shows: the app says not to switch the
   router off (W11). Plug it in again and tap Try again: right after "The
   radio is off.", step 3 lists that slot 2 is on the built-in eSIM (W11).
   If it asks about the card again, answer with Travel card.
6. Step 4 asks to destroy no card, since the card taken out is a place
   card (W4). Go online: GL finds the card's APN again after the clearing
   (H9), and the router screen names it as a travel card, with other IMEIs
   than in swap 1.

### Swap 4: the place card back, with the VPN off and gone

1. Swap the SIM card, leave the normal SIM card in the tray at step 2 and
   switch the router on: step 3 says that the card, by the last four
   digits of its ICCID, is still the one the router had before this swap
   (W10). Cancel. Once the router is off, take the normal SIM card out and
   put the adapter card in, then restart the phone and open the app: it
   shows step 2 (C10).
2. Switch the router on without the phone's cable, and switch the VPN off
   on the router's screen. Then plug the cable in: step 3 stops while the
   card is still off, saying that the VPN is switched off (W12). Delete the
   VPN and tap Try again: step 3 stops again (W9). Set the VPN up again
   from its configuration file.
3. Tap Try again and lock the phone, and unlock it a minute later: the
   step has gone on to its question (C8).
4. The question names the place card, and Continue gives it the IMEIs it
   had after swap 2 (W3).
5. Step 4 asks to destroy the normal SIM card (W4).

### Swap 5: the place card kept, and an adapter card without a profile

1. With the router off, take the adapter card out, disable its profile
   and put it back. Switch the router on and, on the Connect screen, plug
   the cable in as soon as the start-up progress bar is gone: the app
   connects by itself (C6), and the router screen names the card as an
   adapter card with no profile enabled (E13). If the connection came
   within 2 minutes of the power-on, Router checks say that D2, S1 and E5
   don't apply (B20).
2. Right away, swap the SIM card, leaving the card in the tray at step 2.
   If step 1 starts within 2 minutes of the power-on, it waits until the
   router has finished starting before its checks (B20). Step 3 stops at
   the card, saying that its profile isn't enabled, and shuts the router
   down (E13). The phone has reached the router 73 to 263 s after a
   power-on, so the 2 minutes may be over first. The debug log shows the
   router's uptime in seconds after step 1's `cat /proc/uptime`; if
   neither B20 case showed, the run's issue says so.
3. Once the router is off, take the card out, enable its profile, put it
   back and switch the router on. Tap Try again: step 3 says in amber that
   the card is the one from before this swap, and its question names the
   place card (W10). Continue gives the card its IMEIs again.
4. Step 4 says that the router keeps the card with its IMEIs, and asks to
   destroy no card, since the card is still in SIM 2 (W4, W10).

## 5. Removal

In a full run, at the same place, once the router is off after swap 5:

1. Take the card out, so that no card registers from here on.
2. In every full run and coverage pass until the first release is out,
   even if an earlier run did it, reset the router to its factory settings
   in GL's web interface, set its admin password again and keep its Wi-Fi
   off (rule 4). From the second release on, skip this step: the reset
   also resets GL's settings. Over SSH, `/etc/churn/`,
   `/etc/nftables.d/churn.nft` and `/overlay/churn-zeros/` are gone
   (F13). Connect, trusting the router's new key if the reset made one,
   and set the router up: the setup screen takes the factory IMEIs from
   the phone's copy (F5, F14), and the router screen then warns until the
   next swap.
3. With the router on and connected, forget the place card: the router
   screen no longer lists it. Tap Remove Churn from this router, and
   switch the router off and on: the setup screen shows the factory IMEIs
   with no warning (F7).

## 6. Texts and docs

- Read every screen that the run showed: each says what to do, where and
  why (design.md, section 7), and its rules match rules.md word for word.
  A short run reads the screens whose texts the release changed.
- Search the debug logs for the last six digits of each test card's ICCID
  and of every IMEI that the router screen showed: none appears (P6). In a
  full run, the release build's log, shared at the end, holds the last
  three swaps it began, from swap 3's second start on, and nothing from
  before them. In a coverage pass, the log shared at the end holds every
  swap from swap 2 on, since debug builds keep every swap (design.md,
  section 7).
- README.md's status line and its firmware version, which
  `TESTED_PLATFORMS` lists, and the status line of design.md fit the
  release.
- About, in the app's menu, shows the release's version and the SHA-256
  that the draft release's notes give, and its links open in the browser.

## Results

Open an issue for the run, with the versions noted above and whether the run
was full, short or a coverage pass. Each failure gets an issue of its own,
linked there, and after a fix, the steps it affects run again. The release
waits until the run has passed, or until the run's issue says why a failure
doesn't hold it up. Claims that the run confirmed for the first time become
*verified* in router-tests.md, and their status names the run's issue.

Once the runs have passed, the draft's notes sum them up under "Release
tests", after "Checking the APK" at their start: which runs there were,
each with its issue and result, and for a coverage pass, the share of the
app's lines that it reached, without and with the unit tests. The coverage
pass's zip goes on the draft as `coverage-<versionName>.zip`, a name that
nobody takes for the app. The issues stay the record of the runs, since a
draft that a failure ends is deleted along with its notes.

Leave the release build installed with its data, so that the next run's
upgrade starts from it.
