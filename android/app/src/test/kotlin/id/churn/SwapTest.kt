package id.churn

import java.io.IOException
import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwapTest {

    private val fake = FakeRouter()
    private val progress = mutableListOf<Progress>()
    private val asked = mutableListOf<Question>()

    /** The user's answer to step 3's question. */
    private var answer = Answer.TRAVEL_CARD

    /** Runs while step 3 waits for the answer. */
    private var whileAsked = {}

    /** Runs where a step runs the router checks, and returns the lines of those that failed. */
    private var checks = { emptyList<String>() }
    private var placesJson: String? = null
    private val places = PlaceCards(load = { placesJson }, save = { placesJson = it })

    /** Runs before each command that a swap sends to the router, and throws to break it off, as a pulled cable does. */
    private var beforeCommand: (String) -> Unit = {}

    /** The router as the swaps reach it, through [beforeCommand]. */
    private val shell = object : Shell {
        override fun run(command: String, input: ByteArray?, timeoutSeconds: Long): Output {
            beforeCommand(command)
            return fake.run(command, input, timeoutSeconds)
        }

        override fun runPrivately(command: String, input: ByteArray?, timeoutSeconds: Long): Output {
            beforeCommand(command)
            return fake.runPrivately(command, input, timeoutSeconds)
        }
    }

    /** A swap, as the app makes one for each run of a step, with [cardMayBeOn] as step 3's last run left it. */
    private fun newSwap(cardMayBeOn: Boolean = false) = Swap(
        Router(shell),
        { progress += it },
        ask = { question ->
            asked += question
            whileAsked()
            answer
        },
        check = { checks() },
        sleep = { fake.clock += it },
        now = { fake.clock },
        cardMayBeOn = cardMayBeOn,
    )

    private val swap = newSwap()
    private val factory = ImeiPair(fake.imei1, fake.imei2)

    /** The card that the record named when step 1 last ran, which the app notes for step 3. */
    private var before: String? = null

    /** Step 1, the shutdown and the next power-on. Returns the IMEIs the router had, which stay until step 3. */
    private fun prepareAndRestart(): ImeiPair {
        val oldImeis = ImeiPair(fake.imei1, fake.imei2)
        before = record()?.iccid
        swap.prepare()
        swap.shutDown()
        fake.boot()
        return oldImeis
    }

    /** Step 3 with [swap], and the record that the app reads first. Null if the user canceled. */
    private fun giveNewImeis(swap: Swap = this.swap) =
        swap.giveNewImeis(factory, record(), before, places, SecureRandom(), VERSION)

    private fun recordedVersion() = Router(fake).readChurnFolder().version

    private fun record() = Router(fake).readChurnFolder().card

    private fun assertStops(problem: Problem, step: () -> Unit): RouterException {
        try {
            step()
        } catch (e: RouterException) {
            assertEquals(problem, e.problem)
            return e
        }
        throw AssertionError("The step didn't stop")
    }

    private fun assertSafe() {
        assertEquals(emptyList<String>(), fake.unsafe)
        assertEquals(emptyList<String>(), fake.unlocked)
    }

    @Test
    fun step1ParksSlot2OnTheEsimWithTheRadioOff() {
        swap.prepare()
        assertTrue(fake.airplaneMode)
        assertEquals(4, fake.radio)
        assertEquals(Slot2.ESIM, fake.slot2)
        assertNull(fake.esimProfile)
        assertSafe()
        assertEquals(
            listOf(Progress.AIRPLANE_MODE_ON, Progress.RADIO_OFF, Progress.SLOT2_ON_ESIM, Progress.PROFILE_DISABLED),
            progress,
        )
        swap.shutDown()
        assertTrue(fake.poweredOff)
        assertEquals(Progress.SHUTTING_DOWN, progress.last())
    }

    @Test
    fun shutdownWaitsForTheRouterToLeaveTheCableAndTimesIt() {
        val measured = mutableListOf<Pair<Progress, Int>>()
        val shutDown = Swap(
            Router(shell),
            { progress += it },
            ask = { error("Not asked") },
            now = { fake.clock },
            measured = { line, seconds -> measured += line to seconds },
            awaitCableLost = {
                fake.clock += 14_500
                true
            },
        )
        assertTrue(shutDown.shutDown())
        assertTrue(fake.poweredOff)
        assertEquals(Progress.SHUTTING_DOWN, progress.last())
        assertEquals(listOf(Progress.LEFT_CABLE to 14), measured)
    }

    @Test
    fun shutdownSaysWhenTheRouterStaysOnTheCable() {
        val measured = mutableListOf<Pair<Progress, Int>>()
        val shutDown = Swap(
            Router(shell),
            { progress += it },
            ask = { error("Not asked") },
            measured = { line, seconds -> measured += line to seconds },
            awaitCableLost = { false },
        )
        assertFalse(shutDown.shutDown())
        assertEquals(Progress.SHUTTING_DOWN, progress.last())
        assertTrue(measured.isEmpty())
    }

    @Test
    fun step1BegunSoonAfterPowerOnWaitsUntilTheRouterHasStarted() {
        fake.boot()
        // 73 s after a power-on, GL's cellular manager, which the slot switch uses, wasn't there yet on our Mudi 7
        // (#103).
        fake.clock += 73_000
        var checkedAt = 0.0
        checks = {
            checkedAt = fake.uptime
            emptyList()
        }
        swap.prepare()
        assertEquals(listOf(Progress.WAITING_FOR_START, Progress.AIRPLANE_MODE_ON), progress.take(2))
        // The checks, and all that comes after them, once the router has started.
        assertTrue(checkedAt >= Swap.SETTLED_UPTIME_SECONDS)
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step1ChangesNothingIfTheRouterDoesNotFinishStarting() {
        // An uptime that stays under 2 minutes.
        fake.answers["cat /proc/uptime"] = "73.00 100.00\n"
        assertStops(Problem.NOT_STARTED) { swap.prepare() }
        assertEquals(emptyList<String>(), fake.changes)
        assertFalse(fake.airplaneMode)
    }

    @Test
    fun step3StartsOnlyOnceTheRouterHasRestarted() {
        swap.prepare()
        val bootId = swap.bootId()
        // Still shutting down after step 1, or not shut down at all.
        assertFalse(swap.restartedSince(bootId))
        swap.shutDown()
        fake.boot()
        assertTrue(swap.restartedSince(bootId))
        // A swap that an earlier version of the app began, which kept no boot ID.
        assertTrue(swap.restartedSince(null))
    }

    @Test
    fun aFailedCheckStopsBothStepsBeforeTheyChangeSlot2() {
        val failed = listOf("✗ A check (D7)\nFailed: one thing", "✗ Another check (F1)\nFailed: another")
        checks = { failed }
        val e = assertStops(Problem.CHECK_FAILED) { swap.prepare() }
        // The lines of the failed checks follow the problem's text.
        assertEquals("✗ A check (D7)\nFailed: one thing\n\n✗ Another check (F1)\nFailed: another", e.detail)
        assertFalse(fake.airplaneMode)
        assertEquals(emptyList<String>(), fake.changes)
        checks = { emptyList() }
        prepareAndRestart()
        checks = { failed }
        assertStops(Problem.CHECK_FAILED) { giveNewImeis() }
        // Once the router has started, with slot 2 still on the built-in eSIM.
        assertEquals(listOf(Progress.AIRPLANE_MODE_ON, Progress.WAITING_FOR_START), progress.takeLast(2))
        assertTrue(fake.uptime >= 120)
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun stepsGoOnWithANoteOnFirmwareWeHaveNotTested() {
        fake.glVersion = "4.11.0"
        swap.prepare()
        assertEquals(listOf(Progress.UNTESTED_PLATFORM, Progress.AIRPLANE_MODE_ON), progress.take(2))
        assertEquals(Slot2.ESIM, fake.slot2)
        swap.shutDown()
        fake.boot()
        progress.clear()
        giveNewImeis()
        assertEquals(
            listOf(Progress.AIRPLANE_MODE_ON, Progress.WAITING_FOR_START, Progress.UNTESTED_PLATFORM),
            progress.take(3),
        )
        assertTrue(Progress.NEW_IMEIS in progress)
    }

    @Test
    fun stepsGoOnWithANoteWhenTheFirmwareCannotBeRead() {
        fake.failing += "cat /etc/glversion && grep '^DISTRIB_RELEASE=' /etc/openwrt_release"
        swap.prepare()
        assertEquals(Progress.UNTESTED_PLATFORM, progress.first())
    }

    @Test
    fun stepsGoOnWithoutANoteOnFirmwareWeTested() {
        prepareAndRestart()
        giveNewImeis()
        assertFalse(Progress.UNTESTED_PLATFORM in progress)
    }

    @Test
    fun step1LeavesTheImeisAsTheyAre() {
        val oldImeis = prepareAndRestart()
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertTrue(fake.commands.none { "AT+EGMR=1," in it })
    }

    @Test
    fun step1LeavesAnEsimWithoutProfileAsItIs() {
        fake.esimProfile = null
        swap.prepare()
        assertTrue(Progress.NO_PROFILE in progress)
        assertTrue(fake.commands.none { "curl" in it })
        assertSafe()
    }

    @Test
    fun step1AsksAgainWhileTheProfileStaysEnabled() {
        fake.esimRequestsIgnored = 2
        swap.prepare()
        assertNull(fake.esimProfile)
        assertEquals(3, fake.commands.count { "curl" in it })
        assertEquals(
            listOf(
                Progress.AIRPLANE_MODE_ON, Progress.RADIO_OFF, Progress.SLOT2_ON_ESIM, Progress.DISABLING_AGAIN,
                Progress.DISABLING_AGAIN, Progress.PROFILE_DISABLED,
            ),
            progress,
        )
        assertSafe()
    }

    @Test
    fun step1WaitsForASlowReloadWithoutAskingAgain() {
        // Longer than the wait after each request.
        fake.esimReloadMillis = 40_000
        swap.prepare()
        assertNull(fake.esimProfile)
        assertEquals(1, fake.commands.count { "curl" in it })
        assertEquals(Progress.PROFILE_DISABLED, progress.last())
        assertSafe()
    }

    @Test
    fun step1StopsWithTheEsimManagersAnswerIfTheProfileStaysEnabled() {
        fake.esimRequestsIgnored = 3
        val stop = assertStops(Problem.PROFILE_STILL_ENABLED) { swap.prepare() }
        assertEquals(3, fake.commands.count { "curl" in it })
        assertEquals("""http://127.0.0.1:3456/sdk/v1: {"tx_id":"","code":200,"message":"ok"}""", stop.detail)
        assertEquals("8944000000000000123F", fake.esimProfile)
        // So that the user can disable the profile in GL's web interface and run the step again.
        assertTrue(fake.airplaneMode)
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step1SwitchesAgainWhileGlsCellularManagerIsBusy() {
        fake.slot2SwitchesRefused = 2
        swap.prepare()
        assertEquals(Slot2.ESIM, fake.slot2)
        assertEquals(3, fake.switchTimes.size)
        assertTrue(fake.switchTimes.zipWithNext().all { (first, next) -> next - first >= 5_000 })
        assertEquals(
            listOf(
                Progress.AIRPLANE_MODE_ON, Progress.RADIO_OFF, Progress.SWITCHING_AGAIN, Progress.SWITCHING_AGAIN,
                Progress.SLOT2_ON_ESIM, Progress.PROFILE_DISABLED,
            ),
            progress,
        )
        assertSafe()
    }

    @Test
    fun step1StopsWhileGlsCellularManagerStaysBusy() {
        fake.slot2SwitchesRefused = 3
        assertStops(Problem.LOCK_FAILED) { swap.prepare() }
        assertEquals(3, fake.switchTimes.size)
        assertEquals(Slot2.SIM2, fake.slot2)
        assertTrue(fake.airplaneMode)
        assertSafe()
        // Try again runs the step anew.
        swap.prepare()
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step1SwitchesOnlyOnceIfGlRefusesForAnotherReason() {
        fake.slot2SwitchesRefused = 1
        fake.switchError = "invalid argument"
        assertStops(Problem.UNEXPECTED_ANSWER) { swap.prepare() }
        assertEquals(1, fake.switchTimes.size)
        assertSafe()
    }

    @Test
    fun step1ChangesNothingWhileTheScheduledRebootIsOn() {
        fake.scheduledReboot = true
        assertStops(Problem.SCHEDULED_REBOOT) { swap.prepare() }
        assertEquals(emptyList<String>(), fake.changes)
        assertFalse(fake.airplaneMode)
    }

    @Test
    fun step1ChangesNothingWithoutAVpn() {
        fake.vpnTunnel = null
        assertStops(Problem.NO_VPN) { swap.prepare() }
        assertEquals(emptyList<String>(), fake.changes)
        assertFalse(fake.airplaneMode)
    }

    @Test
    fun step1ChangesNothingWhileTheVpnIsSwitchedOff() {
        fake.tunnelOn = false
        fake.tunnelUp = false
        assertStops(Problem.VPN_OFF) { swap.prepare() }
        assertEquals(emptyList<String>(), fake.changes)
        assertFalse(fake.airplaneMode)
    }

    @Test
    fun step1ChangesNothingWhileTheRadioStaysOn() {
        fake.radioStuckOn = true
        assertStops(Problem.RADIO_ON) { swap.prepare() }
        assertEquals(emptyList<String>(), fake.changes)
    }

    @Test
    fun step3WritesTheNewCardsImeisOnceTheRadioIsOff() {
        val oldImeis = prepareAndRestart()
        progress.clear()
        val card = giveNewImeis()!!
        assertEquals("8941000000000000015", card.iccid)
        assertTrue(Imei.isValid(card.imeis.imei1) && Imei.isValid(card.imeis.imei2))
        assertEquals(Imei.offset(factory), Imei.offset(card.imeis))
        assertNotEquals(oldImeis, card.imeis)
        assertEquals(card.imeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(card, record())
        assertEquals(Slot2.SIM2, fake.slot2)
        assertEquals(2, fake.activeSlot)
        assertTrue(fake.airplaneMode)
        assertEquals(4, fake.radio)
        assertSafe()
        val firstChange = fake.changes.drop(fake.changes.indexOfFirst { it.startsWith("eSIM") } + 1).first()
        assertTrue(firstChange, firstChange.substringAfter(" at ").substringBefore(" s").toInt() >= 120)
        assertEquals(
            listOf(
                Progress.AIRPLANE_MODE_ON, Progress.WAITING_FOR_START, Progress.RADIO_OFF, Progress.SIM1_EMPTY,
                Progress.KILL_SWITCH_ON, Progress.FIREWALL, Progress.CONNECTION_CHECK_OFF, Progress.SLOT2_ON_SIM2,
                Progress.SLOT2_ACTIVE, Progress.CARD_FOUND,
                // The question, with slot 2 on the eSIM until the answer.
                Progress.SLOT2_ON_ESIM, Progress.SLOT2_BACK_ON_SIM2, Progress.SAME_CARD,
                Progress.NEW_IMEIS, Progress.CLEARING_HISTORY,
            ),
            progress,
        )
        assertFalse(swap.cardMayBeOn)
    }

    @Test
    fun step3TakesACardWithAnIccidOf18Digits() {
        // Padded to 20 characters, as the modem most likely gives it.
        fake.trayCard = FakeRouter.Card("894100000000000001FF", "228010000000001")
        prepareAndRestart()
        val card = giveNewImeis()!!
        assertEquals("894100000000000001", card.iccid)
        assertEquals(card, record())
        assertSafe()
    }

    @Test
    fun step3ClearsTheHistoryOfEarlierCards() {
        val newCard = fake.trayCard!!.iccid
        fake.recordCards("8949000077777777777F", newCard)
        prepareAndRestart()
        giveNewImeis()
        assertTrue(Router(fake).flashLogOff())
        assertNull(fake.files["/etc/sys_log"])
        assertEquals(setOf(newCard), fake.cardsInSimMap)
        assertEquals(setOf(newCard), fake.cardsInApnHistory)
        assertEquals(setOf(newCard), fake.cardsInEsimRecords)
        assertTrue(fake.freeSpaceOverwritten)
        assertSafe()
    }

    @Test
    fun step3GivesTheEsimManagerAnImeiThatNoCardHas() {
        prepareAndRestart()
        val card = giveNewImeis()!!
        val esimImei = fake.files[FakeRouter.ESIM_IMEI]!!.toString(Charsets.US_ASCII)
        assertTrue(Imei.isValid(esimImei))
        assertEquals(Imei.tac(factory.imei1), Imei.tac(esimImei))
        assertTrue(esimImei !in listOf(FakeRouter.EARLIER_IMEI1, factory.imei1, card.imeis.imei1, card.imeis.imei2))
        // A new one at every step 3.
        fake.trayCard = FakeRouter.Card("8941000000000000023F", "228010000000002")
        prepareAndRestart()
        giveNewImeis()
        assertTrue(fake.files[FakeRouter.ESIM_IMEI]!!.toString(Charsets.US_ASCII) != esimImei)
    }

    @Test
    fun step3StopsIfTheRadioComesOnWhileClearing() {
        // With the switch on, the rules in place and GL's connection check off, the log service's reload is step 3's
        // only reload.
        Router(fake).installFirewall()
        Router(fake).turnSimConnectionCheckOff()
        prepareAndRestart()
        fake.radioOnAtReload = true
        assertStops(Problem.RADIO_ON) { giveNewImeis() }
        assertEquals(Progress.CLEARING_HISTORY, progress.last())
        // The version comes after this last check.
        assertNull(recordedVersion())
    }

    @Test
    fun step3StopsAtAnOverwriteWhoseFillFallsShort() {
        prepareAndRestart()
        fake.overwriteFillFallsShort = true
        val stop = assertStops(Problem.UNEXPECTED_ANSWER) { giveNewImeis() }
        assertEquals(
            "overwrite the free space: 1024 kB free after the fill\n" +
                "ext4's journal turned over with 5 rounds of 4096 folders, writing 90244 kB",
            stop.detail,
        )
        assertEquals(Progress.CLEARING_HISTORY, progress.last())
        assertNull(recordedVersion())
        assertSafe()
        // Try again clears the history again and ends the step.
        fake.overwriteFillFallsShort = false
        assertNotNull(giveNewImeis())
        assertEquals(VERSION, recordedVersion())
    }

    @Test
    fun step3LeavesTheHistoryAloneWithoutACard() {
        fake.recordCards("8949000077777777777F", fake.trayCard!!.iccid)
        prepareAndRestart()
        fake.trayCard = null
        assertStops(Problem.NO_CARD) { giveNewImeis() }
        assertFalse(Router(fake).flashLogOff())
        assertEquals(2, fake.cardsInSimMap.size)
        assertFalse(fake.freeSpaceOverwritten)
    }

    @Test
    fun step3RecordsTheAppsVersionLast() {
        // As on a router whose last swap an earlier version of the app did.
        Router(fake).recordVersion(VERSION - 1)
        prepareAndRestart()
        giveNewImeis()
        assertEquals("$VERSION\n", fake.files["/etc/churn/version"]?.toString(Charsets.UTF_8))
        assertEquals(VERSION, recordedVersion())
    }

    @Test
    fun aStep3ThatStopsKeepsTheVersionItFound() {
        Router(fake).recordVersion(VERSION - 1)
        prepareAndRestart()
        fake.trayCard = null
        assertStops(Problem.NO_CARD) { giveNewImeis() }
        assertEquals(VERSION - 1, recordedVersion())
    }

    @Test
    fun step3TurnsTheKillSwitchOnBeforeTheCardComesOn() {
        prepareAndRestart()
        fake.killSwitchSet = false
        fake.killSwitchInUse = false
        giveNewImeis()
        assertTrue(fake.killSwitchSet && fake.killSwitchInUse)
        val changes = fake.changes.map { it.substringBefore(" at ") }
        assertTrue(changes.indexOf("Enhanced Kill Switch") < changes.lastIndexOf("slot 2"))
        assertSafe()
    }

    @Test
    fun step3LeavesAKillSwitchThatIsOnAsItIs() {
        prepareAndRestart()
        giveNewImeis()
        assertTrue(fake.commands.none { "network reload" in it })
    }

    @Test
    fun step3StopsIfTheRadioComesOnWithTheKillSwitch() {
        prepareAndRestart()
        fake.killSwitchSet = false
        fake.killSwitchInUse = false
        fake.radioOnAtReload = true
        assertStops(Problem.RADIO_ON) { giveNewImeis() }
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step3PutsTheFirewallRulesInPlaceBeforeTheCardComesOn() {
        prepareAndRestart()
        giveNewImeis()
        assertTrue(Router(fake).firewallInPlace())
        val changes = fake.changes.map { it.substringBefore(" at ") }
        assertTrue(changes.indexOf("firewall") in 0 until changes.lastIndexOf("slot 2"))
        assertSafe()
    }

    @Test
    fun step3StopsIfTheRadioComesOnWithTheFirewallRules() {
        prepareAndRestart()
        fake.radioOnAtReload = true
        assertStops(Problem.RADIO_ON) { giveNewImeis() }
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step3LeavesFirewallRulesInPlaceAsTheyAre() {
        Router(fake).installFirewall()
        prepareAndRestart()
        val reloads = fake.commands.count { it == "fw4 reload" }
        giveNewImeis()
        assertEquals(reloads, fake.commands.count { it == "fw4 reload" })
    }

    @Test
    fun step3StopsIfTheFirewallRulesDoNotLoad() {
        prepareAndRestart()
        fake.fw4Rejects = true
        assertStops(Problem.FIREWALL_NOT_LOADED) { giveNewImeis() }
        assertNull(fake.files[Router.FIREWALL])
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step3TurnsGlsConnectionCheckOffBeforeTheCardComesOn() {
        prepareAndRestart()
        giveNewImeis()
        assertEquals("1", fake.kmwanSimDisabled)
        assertTrue(Router(fake).simConnectionCheckOff())
        // GL's setting as it was, for restore.sh.
        assertEquals("0\n", fake.files["/etc/churn/kmwan"]?.toString(Charsets.UTF_8))
        val changes = fake.changes.map { it.substringBefore(" at ") }
        assertTrue(changes.indexOf("connection check") in 0 until changes.lastIndexOf("slot 2"))
        assertSafe()
    }

    @Test
    fun step3KeepsGlsSettingForAConnectionCheckThatHadNone() {
        fake.kmwanSimDisabled = null
        prepareAndRestart()
        giveNewImeis()
        assertEquals("1", fake.kmwanSimDisabled)
        // An empty line, so that restore.sh deletes the setting again.
        assertEquals("\n", fake.files["/etc/churn/kmwan"]?.toString(Charsets.UTF_8))
    }

    @Test
    fun step3LeavesAConnectionCheckThatIsOffAsItIs() {
        Router(fake).turnSimConnectionCheckOff()
        prepareAndRestart()
        val restarts = fake.commands.count { it == "/etc/init.d/kmwan restart" }
        giveNewImeis()
        assertEquals(restarts, fake.commands.count { it == "/etc/init.d/kmwan restart" })
    }

    @Test
    fun step3StopsIfTheRadioComesOnWithTheConnectionCheck() {
        // With the switch on and the rules in place, kmwan's restart is the first reload.
        Router(fake).installFirewall()
        prepareAndRestart()
        fake.radioOnAtReload = true
        assertStops(Problem.RADIO_ON) { giveNewImeis() }
        assertEquals(Progress.FIREWALL, progress.last())
        assertEquals(Slot2.ESIM, fake.slot2)
    }

    @Test
    fun step3StopsIfKmwanStillHoldsTheSimAfterItsRestart() {
        prepareAndRestart()
        fake.kmwanHoldsSim = true
        fake.kmwanRestartIgnored = true
        assertStops(Problem.CONNECTION_CHECK_ON) { giveNewImeis() }
        assertEquals("1", fake.kmwanSimDisabled)
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step3StopsWithoutGlsSettingsForItsConnectionCheck() {
        prepareAndRestart()
        fake.kmwanSimMissing = true
        assertStops(Problem.UNEXPECTED_ANSWER) { giveNewImeis() }
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step3MakesSlot2TheActiveSlot() {
        fake.activeSlot = 1
        prepareAndRestart()
        giveNewImeis()
        assertEquals(2, fake.activeSlot)
        assertSafe()
    }

    @Test
    fun step3SwitchesTheActiveSlotAgainWhileGlsCellularManagerIsBusy() {
        fake.activeSlot = 1
        prepareAndRestart()
        fake.activeSlotSwitchesRefused = 1
        giveNewImeis()
        assertEquals(2, fake.activeSlot)
        assertEquals(1, progress.count { it == Progress.SWITCHING_AGAIN })
        assertSafe()
    }

    @Test
    fun step3TurnsAirplaneModeOnIfItIsOff() {
        prepareAndRestart()
        fake.airplaneMode = false
        giveNewImeis()
        assertTrue(fake.airplaneMode)
        assertSafe()
    }

    @Test
    fun step3StopsWithoutACard() {
        prepareAndRestart()
        fake.trayCard = null
        val before = ImeiPair(fake.imei1, fake.imei2)
        assertStops(Problem.NO_CARD) { giveNewImeis() }
        assertEquals(before, ImeiPair(fake.imei1, fake.imei2))
        // So that the next power-on keeps the card off.
        assertEquals(Slot2.ESIM, fake.slot2)
        assertEquals(Progress.SLOT2_ON_ESIM, progress.last())
        assertFalse(swap.cardMayBeOn)
        assertSafe()
    }

    @Test
    fun step3StopsForACardWithoutAnEnabledProfile() {
        prepareAndRestart()
        fake.trayCard = FakeRouter.Card("89000123456789000001", "001010000000001")
        val before = ImeiPair(fake.imei1, fake.imei2)
        assertStops(Problem.NO_PROFILE_ON_CARD) { giveNewImeis() }
        assertEquals(before, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(Slot2.ESIM, fake.slot2)
    }

    @Test
    fun step3StopsForA9esimCardWithoutAnEnabledProfile() {
        prepareAndRestart()
        // As ours showed itself.
        fake.trayCard = FakeRouter.Card("89111111111111111111", "111111111111111")
        assertStops(Problem.NO_PROFILE_ON_CARD) { giveNewImeis() }
        assertNull(record())
        assertEquals(Slot2.ESIM, fake.slot2)
    }

    @Test
    fun step3WorksAfterACardWasMissing() {
        prepareAndRestart()
        val card = fake.trayCard
        fake.trayCard = null
        assertStops(Problem.NO_CARD) { giveNewImeis() }
        fake.trayCard = card
        fake.boot()
        assertEquals(giveNewImeis()!!.imeis, ImeiPair(fake.imei1, fake.imei2))
        assertSafe()
    }

    @Test
    fun step3sImeisOutlastTheShutdown() {
        prepareAndRestart()
        val card = giveNewImeis()!!
        swap.shutDown()
        assertTrue(fake.poweredOff)
        fake.boot()
        assertEquals(card.imeis, ImeiPair(fake.imei1, fake.imei2))
    }

    @Test
    fun step3RunAgainKeepsTheRecordedPair() {
        prepareAndRestart()
        fake.imeiWritesRefused = true
        assertStops(Problem.UNEXPECTED_ANSWER) { giveNewImeis() }
        val recorded = record()!!
        fake.imeiWritesRefused = false
        assertEquals(recorded, giveNewImeis())
        assertEquals(recorded.imeis, ImeiPair(fake.imei1, fake.imei2))
        // The recorded card brings no question.
        assertEquals(1, asked.size)
    }

    @Test
    fun step3StopsWhenTheModemKeepsItsPairAfterTheWrites() {
        val oldImeis = prepareAndRestart()
        fake.imeiWritesIgnored = true
        assertStops(Problem.IMEIS_NOT_KEPT) { giveNewImeis() }
        // Back on the eSIM, so that the card stays off while the modem has the earlier pair.
        assertEquals(Slot2.ESIM, fake.slot2)
        assertFalse(swap.cardMayBeOn)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        // Recorded before the write, so that a rerun writes the same pair.
        val recorded = record()!!
        assertNotEquals(oldImeis, recorded.imeis)
        fake.imeiWritesIgnored = false
        assertEquals(recorded, giveNewImeis())
        assertEquals(recorded.imeis, ImeiPair(fake.imei1, fake.imei2))
        // The recorded card brings no question.
        assertEquals(1, asked.size)
    }

    @Test
    fun aPairWrittenHalfwayGoesAtPowerOnAndTheRerunWritesBoth() {
        val oldImeis = prepareAndRestart()
        fake.imei2WriteRefused = true
        assertStops(Problem.UNEXPECTED_ANSWER) { giveNewImeis() }
        assertEquals(Slot2.ESIM, fake.slot2)
        val recorded = record()!!
        assertEquals(ImeiPair(recorded.imeis.imei1, oldImeis.imei2), ImeiPair(fake.imei1, fake.imei2))
        // AT+QPRTPARA=1 never came, so the power-on brings the earlier pair back.
        fake.boot()
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        fake.imei2WriteRefused = false
        val changes = fake.changes.size
        assertEquals(recorded, giveNewImeis())
        assertEquals(recorded.imeis, ImeiPair(fake.imei1, fake.imei2))
        val written = fake.changes.drop(changes).map { it.substringBefore(" at ") }.filter { it.startsWith("IMEI") }
        assertEquals(listOf("IMEI 7", "IMEI 11"), written)
        assertEquals(1, asked.size)
    }

    @Test
    fun aNewCardGetsANewPairAndReplacesTheRecord() {
        val firstCard = fake.trayCard
        prepareAndRestart()
        val first = giveNewImeis()!!
        prepareAndRestart()
        fake.trayCard = OTHER_CARD
        val second = giveNewImeis()!!
        assertEquals("8949000077777777777", second.iccid)
        assertNotEquals(first.imeis, second.imeis)
        assertEquals(second, record())
        // Used again after another card, the first card gets a new pair too.
        prepareAndRestart()
        fake.trayCard = firstCard
        val third = giveNewImeis()!!
        assertEquals(first.iccid, third.iccid)
        assertNotEquals(first.imeis, third.imeis)
    }

    @Test
    fun step3WritesNothingBeforeTheAnswer() {
        prepareAndRestart()
        val first = giveNewImeis()
        val oldImeis = prepareAndRestart()
        fake.trayCard = OTHER_CARD
        whileAsked = {
            assertEquals(first, record())
            assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
            // So that the card stays off if the router is switched off and on before the answer.
            assertEquals(Slot2.ESIM, fake.slot2)
            assertSafe()
        }
        val second = giveNewImeis()!!
        assertEquals(Question.NewCard(second.iccid), asked.last())
        assertEquals(second, record())
        // A travel card stays off the place list.
        assertEquals(emptyList<PlaceCard>(), places.all)
    }

    @Test
    fun aQuestionLeftUnansweredStopsStep3WithTheCardOff() {
        val oldImeis = prepareAndRestart()
        // As the app's wait for the answer ends after 10 minutes.
        whileAsked = { throw RouterException(Problem.NOT_ANSWERED) }
        assertStops(Problem.NOT_ANSWERED) { giveNewImeis() }
        assertEquals(Slot2.ESIM, fake.slot2)
        assertFalse(swap.cardMayBeOn)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertNull(record())
        assertSafe()
        // Try again asks again.
        whileAsked = {}
        val card = giveNewImeis()!!
        assertEquals(listOf(Question.NewCard(card.iccid), Question.NewCard(card.iccid)), asked)
        assertEquals(card.imeis, ImeiPair(fake.imei1, fake.imei2))
    }

    @Test
    fun aNewPlaceCardJoinsThePlaceListBeforeItsImeisAreWritten() {
        val oldImeis = prepareAndRestart()
        answer = Answer.PLACE_CARD
        fake.imeiWritesRefused = true
        assertStops(Problem.UNEXPECTED_ANSWER) { giveNewImeis() }
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(listOf(PlaceCard(record()!!)), places.all)
    }

    @Test
    fun aPlaceCardGetsItsKeptPairWhenTheUserContinues() {
        val placeCard = fake.trayCard
        prepareAndRestart()
        answer = Answer.PLACE_CARD
        val place = giveNewImeis()!!
        prepareAndRestart()
        fake.trayCard = OTHER_CARD
        answer = Answer.TRAVEL_CARD
        giveNewImeis()
        prepareAndRestart()
        fake.trayCard = placeCard
        answer = Answer.CONTINUE
        assertEquals(place, giveNewImeis())
        assertEquals(Question.KnownPlaceCard(PlaceCard(place)), asked.last())
        assertEquals(place.imeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(place, record())
    }

    @Test
    fun cancelingLeavesSlot2OnTheEsimAndWritesNothing() {
        val oldImeis = prepareAndRestart()
        answer = Answer.CANCEL
        assertNull(giveNewImeis())
        // Before the shutdown, so that the card stays off at the next power-on.
        assertEquals(Slot2.ESIM, fake.slot2)
        assertFalse(swap.cardMayBeOn)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertNull(record())
        assertNull(recordedVersion())
        assertEquals(emptyList<PlaceCard>(), places.all)
        assertFalse(fake.freeSpaceOverwritten)
        assertSafe()
        // Back at step 2, the user puts in another card.
        swap.shutDown()
        fake.trayCard = OTHER_CARD
        fake.boot()
        answer = Answer.TRAVEL_CARD
        assertEquals(giveNewImeis(), record())
    }

    @Test
    fun step3StopsIfTheCardChangesWhileItAsks() {
        val oldImeis = prepareAndRestart()
        whileAsked = { fake.trayCard = OTHER_CARD }
        assertStops(Problem.CARD_CHANGED) { giveNewImeis() }
        assertFalse(Progress.SAME_CARD in progress)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertNull(record())
        assertEquals(Slot2.ESIM, fake.slot2)
        assertSafe()
    }

    @Test
    fun step3ChangesNothingWhileTheRadioStaysOn() {
        prepareAndRestart()
        fake.radioStuckOn = true
        val changes = fake.changes.size
        assertStops(Problem.RADIO_ON) { giveNewImeis() }
        assertEquals(changes, fake.changes.size)
        assertEquals(Slot2.ESIM, fake.slot2)
    }

    @Test
    fun step3StopsWhileTheCardIsOffIfTheVpnIsSwitchedOff() {
        val oldImeis = prepareAndRestart()
        fake.tunnelOn = false
        fake.tunnelUp = false
        progress.clear()
        val changes = fake.changes.size
        assertStops(Problem.VPN_OFF) { giveNewImeis() }
        assertEquals(listOf(Progress.AIRPLANE_MODE_ON), progress)
        assertFalse(swap.cardMayBeOn)
        assertEquals(changes, fake.changes.size)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(Slot2.ESIM, fake.slot2)
        // Run again once it is switched on.
        fake.tunnelOn = true
        fake.tunnelUp = true
        val card = giveNewImeis()!!
        assertEquals(card.imeis, ImeiPair(fake.imei1, fake.imei2))
        assertSafe()
    }

    @Test
    fun step3StopsWhileTheCardIsOffIfTheVpnIsGone() {
        val oldImeis = prepareAndRestart()
        fake.vpnTunnel = null
        progress.clear()
        val changes = fake.changes.size
        assertStops(Problem.VPN_GONE) { giveNewImeis() }
        // Before the wait for the router to finish starting.
        assertEquals(listOf(Progress.AIRPLANE_MODE_ON), progress)
        assertFalse(swap.cardMayBeOn)
        assertEquals(changes, fake.changes.size)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(Slot2.ESIM, fake.slot2)
        // Run again once a VPN is set up.
        fake.vpnTunnel = "wgclient1"
        val card = giveNewImeis()!!
        assertEquals(card.imeis, ImeiPair(fake.imei1, fake.imei2))
        assertSafe()
    }

    @Test
    fun step3StopsWhileTheCardIsOffIfTheSim1TrayHoldsACard() {
        val oldImeis = prepareAndRestart()
        fake.tray1Card = OTHER_CARD
        progress.clear()
        val changes = fake.changes.size
        assertStops(Problem.SIM1_CARD) { giveNewImeis() }
        // Once the router has finished starting, before anything changes.
        assertEquals(listOf(Progress.AIRPLANE_MODE_ON, Progress.WAITING_FOR_START, Progress.RADIO_OFF), progress)
        assertEquals(changes, fake.changes.size)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(Slot2.ESIM, fake.slot2)
        assertNull(record())
        // Run again once the user has switched the router off, taken the card out and switched it on.
        fake.tray1Card = null
        fake.boot()
        val card = giveNewImeis()!!
        assertEquals(card.imeis, ImeiPair(fake.imei1, fake.imei2))
        assertSafe()
    }

    @Test
    fun step3ChangesNothingIfTheRouterDoesNotFinishStarting() {
        prepareAndRestart()
        fake.uptimeBroken = true
        val changes = fake.changes.size
        assertStops(Problem.NOT_STARTED) { giveNewImeis() }
        assertEquals(changes, fake.changes.size)
        assertEquals(Slot2.ESIM, fake.slot2)
    }

    @Test
    fun stepsCanRunAgain() {
        swap.prepare()
        swap.prepare()
        swap.shutDown()
        fake.boot()
        val card = giveNewImeis()
        assertEquals(card, giveNewImeis())
        assertSafe()
    }

    @Test
    fun aFirstSwapAsksOnlyAboutTheNewCard() {
        prepareAndRestart()
        val card = giveNewImeis()!!
        assertEquals(listOf(Question.NewCard(card.iccid)), asked)
    }

    @Test
    fun keepingTheOldCardKeepsItsImeis() {
        prepareAndRestart()
        val first = giveNewImeis()!!
        val oldImeis = prepareAndRestart()
        progress.clear()
        answer = Answer.CONTINUE
        whileAsked = {
            // So that the card stays off if the router is switched off and on before the answer.
            assertEquals(Slot2.ESIM, fake.slot2)
            assertSafe()
        }
        assertEquals(first, giveNewImeis())
        // Asked, so that a user who put it back by mistake doesn't go on with it, believing it new.
        assertEquals(Question.CardFromBefore(first.iccid, place = null), asked.last())
        assertEquals(first.imeis, oldImeis)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(first, record())
        assertEquals(
            listOf(Progress.CARD_FROM_BEFORE, Progress.SLOT2_ON_ESIM, Progress.SLOT2_BACK_ON_SIM2, Progress.SAME_CARD),
            progress.dropWhile { it != Progress.CARD_FROM_BEFORE }.take(4),
        )
        assertFalse(Progress.CARD_FOUND in progress)
        assertSafe()
    }

    @Test
    fun keepingAPlaceCardNamesIt() {
        prepareAndRestart()
        answer = Answer.PLACE_CARD
        val place = giveNewImeis()!!
        prepareAndRestart()
        answer = Answer.CONTINUE
        assertEquals(place, giveNewImeis())
        assertEquals(Question.CardFromBefore(place.iccid, PlaceCard(place)), asked.last())
    }

    @Test
    fun cancelingAtTheOldCardLeavesSlot2OnTheEsim() {
        prepareAndRestart()
        val first = giveNewImeis()!!
        val oldImeis = prepareAndRestart()
        answer = Answer.CANCEL
        assertNull(giveNewImeis())
        assertEquals(Question.CardFromBefore(first.iccid, place = null), asked.last())
        assertEquals(Slot2.ESIM, fake.slot2)
        assertEquals(oldImeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(first, record())
        assertSafe()
        // Back at step 2, the user puts in the new card.
        swap.shutDown()
        fake.trayCard = OTHER_CARD
        fake.boot()
        answer = Answer.TRAVEL_CARD
        val second = giveNewImeis()!!
        assertEquals(Question.NewCard(second.iccid), asked.last())
    }

    @Test
    fun step3RunAgainAfterTheNewCardAsksNothingMore() {
        prepareAndRestart()
        giveNewImeis()
        prepareAndRestart()
        fake.trayCard = OTHER_CARD
        val second = giveNewImeis()!!
        val questions = asked.size
        // Run again, as after a shutdown that failed: the record names the new card now.
        assertEquals(second, giveNewImeis())
        assertEquals(questions, asked.size)
    }

    /**
     * What a run of step 3 that lost its connection left, in [cutOff]: [sent], the commands that reached the router,
     * all of the run's without a cut; whether the step warned that the new card may be on, [warned]; and whether the
     * power-on after it registered the new card with the pair of the card before, [linked].
     */
    private class Cut(val sent: List<String>, val warned: Boolean, val linked: Boolean)

    /**
     * Swaps from a card with a pair of its own to [OTHER_CARD], with step 3's connection broken before its command
     * [at], counted from 0, as when the cable comes out. The user then switches the router off and on, plugs the cable
     * in again and taps Try again, and step 3 runs to its end, which the test checks, as it does the next power-on.
     */
    private fun cutOff(at: Int?): Cut {
        prepareAndRestart()
        giveNewImeis()!!
        val oldImeis = prepareAndRestart()
        fake.trayCard = OTHER_CARD
        val sent = mutableListOf<String>()
        // The command at the cut and every one after it fail.
        beforeCommand = { command ->
            if (sent.size == at) throw IOException("Broken pipe")
            sent += command
        }
        runCatching { giveNewImeis() }
        val warned = swap.cardMayBeOn
        fake.boot()
        val linked = fake.registrations.any { it == OTHER_CARD.iccid to oldImeis }
        beforeCommand = {}
        // As the app makes the next run, from what this one left.
        val rerun = newSwap(cardMayBeOn = warned)
        val card = giveNewImeis(rerun)!!
        assertFalse(rerun.cardMayBeOn)
        assertEquals(card.imeis, ImeiPair(fake.imei1, fake.imei2))
        assertSafe()
        rerun.shutDown()
        fake.boot()
        assertEquals(OTHER_CARD.iccid to card.imeis, fake.registrations.last())
        return Cut(sent, warned, linked)
    }

    @Test
    fun aStep3CutOffAnywhereWarnsWheneverAPowerOnWouldLinkTheCards() {
        val all = SwapTest().cutOff(at = null).sent
        val cuts = all.indices.map { SwapTest().cutOff(at = it) }
        // While a power-on would link the cards, only what the switches, the card's answer, its record and the write
        // of its pair need comes, no reload and no clearing.
        val window = listOf("gl_modem -B cpu AT", "get_result_AT", "uci get", "_feature_config", "/etc/churn/card")
        assertTrue(cuts.any { it.linked })
        for ((at, cut) in cuts.withIndex()) {
            val where = "cut before command $at, ${all[at]}"
            if (cut.linked) {
                assertTrue(where, cut.warned)
                assertTrue(where, window.any { it in all[at] })
            }
            // A false alarm comes at most two commands from the window's edges.
            val near = cuts.subList(maxOf(at - 2, 0), minOf(at + 3, cuts.size))
            if (cut.warned) assertTrue(where, near.any { it.linked })
        }
    }

    @Test
    fun aStep3WhoseAnswerBreaksOffAfterTheSwitchStillParksSlot2() {
        prepareAndRestart()
        // One answer lost, as with sshj's "Timeout expired", on a connection that still works.
        var lost = false
        beforeCommand = { command ->
            if (!lost && "AT+EGMR=1,7" in command) {
                lost = true
                throw IOException("Timeout expired")
            }
        }
        val e = runCatching { giveNewImeis() }.exceptionOrNull()
        assertTrue(e.toString(), e is IOException)
        // So that the card stays off if the router is switched off and on before the next run.
        assertEquals(Slot2.ESIM, fake.slot2)
        assertEquals(Progress.SLOT2_ON_ESIM, progress.last())
        assertFalse(swap.cardMayBeOn)
        assertSafe()
        // The pair was recorded before the write, so the next run writes the same one, without a question.
        val recorded = record()!!
        assertEquals(recorded, giveNewImeis(newSwap()))
        assertEquals(recorded.imeis, ImeiPair(fake.imei1, fake.imei2))
        assertEquals(1, asked.size)
    }

    @Test
    fun step3RunAgainParksSlot2BeforeAnythingThatMightTurnTheRadioOn() {
        prepareAndRestart()
        // As a run that lost the cable on the tray left it, here with the Enhanced Kill Switch turned off since.
        fake.slot2 = Slot2.SIM2
        fake.killSwitchSet = false
        fake.killSwitchInUse = false
        progress.clear()
        fake.changes.clear()
        giveNewImeis()!!
        assertEquals(
            listOf(
                Progress.AIRPLANE_MODE_ON, Progress.WAITING_FOR_START, Progress.RADIO_OFF, Progress.SLOT2_ON_ESIM,
                Progress.SIM1_EMPTY, Progress.KILL_SWITCH_ON,
            ),
            progress.take(6),
        )
        assertEquals(listOf("slot 2", "Enhanced Kill Switch"), fake.changes.take(2).map { it.substringBefore(" at ") })
        assertFalse(swap.cardMayBeOn)
        assertSafe()
    }

    @Test
    fun aStep3ThatFindsSlot2OnTheEsimDropsTheWarning() {
        prepareAndRestart()
        // From the warning of a run cut off before GL had its switch to the tray. Right after the power-on the modem
        // doesn't answer yet, so this run can't read slot 2 at its start.
        val next = newSwap(cardMayBeOn = true)
        fake.tray1Card = OTHER_CARD
        assertStops(Problem.SIM1_CARD) { giveNewImeis(next) }
        assertFalse(next.cardMayBeOn)
    }

    @Test
    fun aStep3ThatFindsSlot2OnTheTrayWarnsUntilARunParksIt() {
        prepareAndRestart()
        // As a run that lost the cable on the tray, before the card's pair was saved, left it, with the modem answering
        // from the start. The connection breaks again right after this run's first command.
        fake.slot2 = Slot2.SIM2
        fake.modemAnswersFrom = 0.0
        var sent = 0
        beforeCommand = { if (sent++ > 0) throw IOException("Broken pipe") }
        assertTrue(runCatching { giveNewImeis() }.exceptionOrNull() is IOException)
        assertTrue(swap.cardMayBeOn)
        // The next run, after a power-on, stops before its park while the modem doesn't answer, so it can't read slot
        // 2 and keeps the warning.
        beforeCommand = {}
        fake.boot()
        fake.modemAnswersFrom = Double.MAX_VALUE
        val next = newSwap(cardMayBeOn = swap.cardMayBeOn)
        assertStops(Problem.RADIO_ON) { giveNewImeis(next) }
        assertTrue(next.cardMayBeOn)
        assertEquals(Slot2.SIM2, fake.slot2)
        // Once the modem answers, the run after it parks slot 2 first and goes on.
        fake.modemAnswersFrom = 0.0
        val last = newSwap(cardMayBeOn = next.cardMayBeOn)
        progress.clear()
        giveNewImeis(last)!!
        assertEquals(
            listOf(Progress.AIRPLANE_MODE_ON, Progress.WAITING_FOR_START, Progress.RADIO_OFF, Progress.SLOT2_ON_ESIM),
            progress.take(4),
        )
        assertFalse(last.cardMayBeOn)
        assertSafe()
    }

    private companion object {
        val OTHER_CARD = FakeRouter.Card("8949000077777777777F", "228010000000002")

        /** The version code of the app that runs the swaps. */
        const val VERSION = 7
    }
}
