# Rules

The app shows these rules in this wording when you first start it and on
its Connect and router screens, and a unit test keeps the two the same.
Here, each is followed by its reason. The measurements and design choices
that the reasons refer to are in [design.md](design.md).

Each card's network records where and when the card was used. Churn's new
IMEIs keep these records apart, and the rules keep everything else from
tying them to each other or to you.

A card here is a normal SIM card or an eSIM adapter card, and Churn knows
two kinds. A travel card is used on the go and never again once you've
swapped it out. A place card is a new card for one place you return to,
other than home and work, and you use it there on every visit and nowhere
else.

Each rule closes a way to tie cards together, or to the user, that new
IMEIs leave open: a place, a device, account or identifier that goes along
from one card to the next, a name, or the timing of a swap (design.md,
section 1). Rules 1 to 8 allow no compromise: breaking one ties cards
together or to the user, whatever the others do. Rules 9 and 10 keep the
user's name off the cards and off the VPN account that sees them all. That
matters as much, but the law, or the ways the user can pay, don't always
allow it, so they apply wherever the user can. Rules 11 to 13 make it harder
still to tie cards together or to the user, and rule 11 says what to do when
it can't be followed.

Always follow these rules:

1. Switch the router off before you get home, to work or to any other place
   you return to, and keep it switched off or without a card there. The only
   exception is a place card at its own place.

   Why: a router with a card registers wherever it is switched on, even in
   airplane mode, while one without a card stays silent (design.md,
   section 6). A place the user returns to points to them, so a card that
   registers there is tied to the user and to every other card used there.
   Switching off before arriving keeps the router from ever registering
   there.

   Home and work point to the user most directly, and a phone with a SIM is
   usually on there, right next to any card, so no card is used there. At
   other places the user returns to, a place card is allowed: it ties only
   the visits to its own place, where the user would otherwise go online
   with their phone, whose SIM would tie those visits to the user and to
   everywhere else they go.

2. Before you leave home or work with the router, remove the SIM card or
   disable the eSIM profile in every phone, tablet, watch or laptop you
   carry, and keep it that way until you're back home or at work.

   Why: a phone, or any other device with an active SIM, that travels with
   the router is seen at the same cells as each of the router's cards.
   Matching the two timelines ties every card to the device, and usually to
   its owner. Airplane mode only while the router is on isn't enough: the
   device's last cell before it goes quiet and its first after it comes
   back frame each of the router's sessions. Removing the SIM card or
   disabling the eSIM profile is also safer than airplane mode, which one
   tap undoes. We measured that a GrapheneOS phone transmits nothing with
   its eSIM profile disabled, even with airplane mode off.

   Only getting back home or to work ends this. At a place card's place, a
   device with its SIM on would be seen at the same cells and times as the
   place card, which ties the card to the device and so to its owner.
   Anywhere else, each time the device comes back on during a trip frames
   the router's sessions more tightly.

3. Use the router only with devices that run Linux, or an Android system
   built for privacy, such as GrapheneOS. That rules out Windows, macOS,
   iPhones, iPads, Chromebooks and the Android that most phones and
   tablets come with.

   Why: a device used with the router travels with it, and its accounts, or
   the SIM it usually holds, tie it to its owner. If it tells its maker
   where it is, that timeline matched against a carrier's records ties
   every card the router used along the way (inferred). A closed-source
   system can do so whatever its settings say, and nobody outside can check
   what it sends. Linux, and Android systems built for privacy such as
   GrapheneOS, are open source, so what they send can be checked. What is
   known about the others:

   - In 2017, Android phones sent the cells around them to Google with
     location services off, even without a SIM and after a factory reset;
     Google said it had discarded the data and would stop
     ([Quartz](https://qz.com/1131515/google-collects-android-users-locations-even-when-location-services-are-disabled)).
   - In 2021, an idle Pixel and an idle iPhone contacted Google and Apple
     every 4.5 minutes on average and sent the IMEI, the hardware serial
     number and the SIM's IMSI, even after the user opted out of telemetry
     ([study](https://www.scss.tcd.ie/Doug.Leith/pubs/apple_google2.pdf)).
   - With location services on, Windows sends the Wi-Fi networks and cells
     around it to Microsoft, which says it removes what identifies the
     device ([Microsoft](https://support.microsoft.com/help/4468240)), and
     Windows Home and Pro can't turn off the diagnostic data they send
     ([Microsoft](https://learn.microsoft.com/en-us/windows/privacy/configure-windows-diagnostic-data-in-your-organization)).

4. Connect to the router by cable only, and keep its Wi-Fi off.

   Why: Wi-Fi broadcasts the router's network name and hardware address
   wherever it goes. Anyone nearby can record them, and Wi-Fi location
   databases learn them from the phones and laptops that see them, those
   connected to the router included. The same name and address then tie
   each card's places to the next card's. A cable broadcasts nothing.

5. Send all traffic through the router's VPN, and don't use the router
   without it.

   Why: without a VPN, every service used through the router sees the
   current card's IP address and logs it with the account, so one account
   ties all cards together, as the IMEI would. The carrier also sees the
   traffic, whose pattern can probably recognize the same devices across
   cards (inferred). A VPN on the router covers every device behind it. The
   app keeps traffic from going around it: it swaps only with a WireGuard
   VPN set up, turns on GL's Enhanced Kill Switch, adds firewall rules that
   let nothing but the VPN use the card, the router's own traffic
   included, and turns off GL's connection check for the card, which
   pings past those rules (design.md, section 7). Whether that also holds
   while the router boots is open (design.md, section 10).

6. Put cards only into the SIM 2 tray, never put a second profile on an
   eSIM adapter card, and don't use the router's built-in eSIM.

   Why: each part keeps an identifier from going out with more than one
   card, or a card from registering before it has its IMEIs.

   - The built-in eSIM's EID never changes and goes to the provider's
     server with every profile download, which ties all its profiles
     together. With a profile enabled, it also emits for more than 8 s at
     every boot while slot 2 is set to it (design.md, section 6).
   - An eSIM adapter card has an EID too, so any second profile on it is
     tied to the first.
   - A card in the SIM 1 tray emits for more than 8 s at every boot,
     whatever the settings. A card in the SIM 2 tray stays off until the
     app has written its IMEIs (design.md, sections 6 and 7).

7. Start each swap right after you're done with the old card, before you
   switch the router off. If you've switched it off already, take the old
   card out before you switch it on again, and start the swap well away from
   home, work and any other place you return to. Switch the new card on
   later, and somewhere else.

   Why: steps 1 to 3 never show the new card: it stays off until step 3 has
   written its IMEIs, and first registers at step 4's power-on (design.md,
   sections 4 and 7). What they can show is the old card. When the swap
   starts right after the user is done with that card, the router is still
   on, so step 1 needs no power-on. In step 2, the user switches the router
   on again where step 1 ran. Slot 2 is then on the built-in eSIM, so only
   the eSIM's short bursts go out. These likely carry no IMEI; if they do,
   which only 3G would allow, they carry the old card's, which show nothing
   new where that card was just in use (design.md, section 4). So steps 1 to
   3 may run wherever the user was using the old card, a place card's own
   place included. At the first swap, that can be home or work, if the
   router was used there before Churn.

   If the user switched the router off without starting the swap, for
   example because they forgot, step 1 needs a power-on, and a card in the
   router registers at every power-on, on any network (design.md,
   section 6). With the old card still in, the swap's place and time would
   be that card's last sighting, and the new card's start would have to keep
   away from that as well. With the old card out, that power-on emits
   nothing (design.md, section 6), which leaves only step 2's bursts. Those
   could carry the old card's IMEIs only if a 3G network asks for them, and
   even then they show only the old card. Away from the places that point to
   the user, that only adds a sighting to the old card's history, and the
   new card's later start elsewhere keeps the two apart. Sending users back
   to where the old card may be used would be safer still, but few would go.

   Step 4's power-on is the new card's first sighting. Where and when the
   old card went quiet, one Mudi 7 IMEI stopping and another starting would
   be easy to match, even across two carriers' records (design.md,
   section 1). Later and somewhere else, the new card's start doesn't line
   up with the old card's end.

8. Once you've swapped out a travel card, destroy it away from home. If you
   run out of new cards, keep using the current one until you get a new
   one.

   Why: a travel card put back in brings back its IMSI and ICCID, which
   ties its earlier use to today, and an eSIM adapter card brings back its
   EID as well (rule 6). The router records only the current card, so the
   old card also gets new IMEIs, which shows its issuer that the IMEI was
   rewritten (design.md, section 4). Keeping the current card ties nothing
   new, which makes it the fallback. A used travel card found with the user
   ties them to its whole history, so it is destroyed: cut through the chip,
   and for an eSIM adapter card the adapter goes too, since its EID ties its
   profiles together (rule 6). A place card is the one card that goes back
   in, at its own place only (rule 1).

Without these rules, your cards can be tied to your name, so follow them
wherever you can:

<!-- markdownlint-disable MD029 -->
9. Use cards that aren't registered to your name.

   Why: a card registered to a name ties every IMEI it is used with, and
   every place, to that name. Churn can't undo that.

   Where every card must be registered, the user may still be able to
   buy a profile for an eSIM adapter card from a provider abroad that
   asks for no ID, and pay for it in a way that isn't tied to a name,
   such as Monero (rule 10). As for rewriting IMEIs, these documents
   don't say where that is legal. The route brings links of its own
   (inferred):

   - The provider's server learns the adapter card's EID when it
     downloads the profile (rule 6), and it sees the IP address the
     download comes from, as the seller sees the purchase's. Both go
     through a VPN. The router could download the profile only during a
     swap, with the old card out, over Wi-Fi or Ethernet, where its own
     traffic goes past the VPN (design.md, section 10). An LPA on a Linux
     computer, with the adapter card in a USB card reader, loads it before
     the swap instead.
   - An account or email address used for more than one purchase ties
     the profiles bought with it to each other, and so their cards.
   - An adapter card's seller may record which cards it sent to whom,
     and which in one order. Paying for them in a way that isn't tied to
     a name keeps that record from leading to the user, and separate
     orders keep it from tying the cards to each other.

10. Pay for your cards and the VPN in a way that isn't tied to your name.

    Why: whoever sells a card, or a top-up for it, can tie the card to the
    payment, whether or not the card is registered. The VPN provider sees
    each card's IP address in turn, all under one VPN account. A payment
    tied to a name ties its card to that name, and a VPN account paid that
    way ties all the cards to it.

For maximum privacy, also follow these rules where you can:

11. Get each new card from a different provider than the last one and than
    your place cards. If you can't, start using it somewhere else and some
    days after you stopped using the last one.

    Why: a provider that issues two consecutive cards sees one Mudi 7 IMEI
    stop and another start, both with a rare TAC and possibly in the same
    area, so timing and place could tie them together (inferred). A
    different provider sees only one of them. A place card's provider sees
    it stop at the end of every visit, so a new card from that provider
    could be matched to it in the same way. Where the same provider can't be
    avoided, a different place and a gap of some days make the stop and the
    start harder to match.

12. Vary when you swap cards, and where you switch the radio on and off.

    Why: regular habits, such as always swapping on the same day or at the
    same station, can tie cards together without any identifier.

13. Block the SIM 1 tray, for example with a drop of hot glue.

    Why: a card put into the SIM 1 tray by mistake emits at the next boot,
    wherever that happens (rule 6). Step 3 stops if it finds one, but only
    after that boot. A new card put there in a swap has then registered
    where and when the old one went quiet, which ties the two, and at home,
    at work or a place card's place it ties the new card to that place too.
    A blocked tray rules the mistake out.
<!-- markdownlint-enable MD029 -->
