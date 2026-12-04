package id.churn

import java.security.SecureRandom

/**
 * Tier 2's removal test (router-tests.md, "Removal and clearing"): restore.sh run as Remove Churn runs it, the router
 * then set up again as it was, with the card's record, the IMEIs it had, Churn's firewall rules and GL's connection
 * check, and the SIM history cleared twice as step 3 clears it. restore.sh deletes the zero files, so the first
 * clearing fills all of the flash's free space: the test runs once for each firmware. Only debug builds have it.
 */
class RemovalTest(
    router: Router,
    report: (Progress) -> Unit,
    check: () -> List<String>,
    /** Sets the router up as setup does, with the factory IMEIs, keeping the SIM history of the card with the ICCID. */
    private val setUpFolder: (ImeiPair, String?) -> Unit,
    sleep: (Long) -> Unit = Thread::sleep,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) : Swap(router, report, ask = { error("The removal test asks nothing") }, check, sleep, now) {

    /** The IDs of the claims that the part of the test under way confirms, which a failure names. */
    var testing = emptyList<String>()
        private set

    /**
     * Runs the test, in the app with the version code [version], with [random] making up the digits of the probe that
     * the second clearing is to leave no trace of. [save] gets what setting the router up again takes, before
     * restore.sh runs, to keep on the phone, and null once the router is set up again. A test that stops sets the
     * router up again if the radio is still off, and otherwise leaves that to [setUpAgain].
     */
    fun run(version: Int, random: SecureRandom, save: (RemovalStart?) -> Unit) {
        val folder = router.readChurnFolder()
        val factory = folder.factory ?: throw RouterException(Problem.NOT_SET_UP)
        // As in the dry run: airplane mode on, the radio off, and slot 2 on the built-in eSIM with no profile enabled,
        // so that a power-on before the router is set up again registers nowhere.
        prepare(disableProfile = false)
        if (router.cardInSim1Tray()) throw RouterException(Problem.SIM1_CARD)
        report(Progress.SIM1_EMPTY)
        // An earlier version's rules come back as this version's, as the next swap's step 3 would replace them.
        val start = RemovalStart(
            factory,
            folder.card,
            router.imeis(),
            router.firewallInPlace(earlierVersion = folder.olderThan(version)),
            router.simConnectionCheckOff(),
            folder.version,
        )
        // GL's setting for its log's file as restore.sh leaves it: Churn's copy, or without one, as it is.
        val logFile = router.logFileCopy() ?: router.setting(Router.LOG_FILE)
        // The same for its connection check over the SIM, where an empty copy stands for no setting.
        val kmwan = router.kmwanCopy().let { if (it != null) it.ifEmpty { null } else router.setting(Router.KMWAN_SIM) }
        val zeros = router.zeroFiles()
        val free = router.overlayFreeKb()
        save(start)
        var numbers = emptyList<String>()
        try {
            part("F12") {
                if (!router.restoreFactoryImeis().endsWith(LAST_LINE_END)) {
                    throw RouterException(Problem.UNEXPECTED_ANSWER, "restore.sh: its last line is missing")
                }
                report(Progress.RESTORED)
            }
            // Saved too, which only a reboot shows (tier 3).
            part("F7") {
                if (router.imeis() != start.factory) {
                    throw RouterException(Problem.UNEXPECTED_ANSWER, "AT+EGMR=0: other IMEIs after restore.sh")
                }
                checkRadioOff()
                report(Progress.FACTORY_IMEIS)
            }
            // With the folder, Churn's record of the card is gone too.
            part("F8", "F12") {
                if (router.churnFolderListing() != null) {
                    throw RouterException(Problem.UNEXPECTED_ANSWER, "${Router.CHURN} is still there after restore.sh")
                }
                if (router.exists(Router.KEEP_FILE)) {
                    throw RouterException(
                        Problem.UNEXPECTED_ANSWER,
                        "${Router.KEEP_FILE} is still there after restore.sh",
                    )
                }
                report(Progress.FOLDER_GONE)
            }
            part("F9") {
                if (router.setting(Router.LOG_FILE) != logFile) {
                    throw RouterException(Problem.UNEXPECTED_ANSWER, "${Router.LOG_FILE} isn't as before Churn")
                }
                report(Progress.LOG_SETTING_BACK)
            }
            // Where restore.sh leaves GL's log on. logread opens the file as the log service starts it, and the app
            // deleted it at the last clearing.
            if (logFile != null) {
                part("H3") {
                    if (flashLogWritten(router) != CheckResult.Passed || !router.exists(logFile)) {
                        throw RouterException(Problem.UNEXPECTED_ANSWER, "logread doesn't write $logFile")
                    }
                    report(Progress.LOG_WRITTEN)
                }
            }
            // With the folder, the link to the zero files is gone too.
            part("F10") {
                if (router.zeroFiles().count != 0) {
                    throw RouterException(Problem.UNEXPECTED_ANSWER, "/overlay still has zero files after restore.sh")
                }
                // Less what GL and its log wrote since.
                if (router.overlayFreeKb() < free + zeros.kb - FREE_SLACK_KB) {
                    throw RouterException(Problem.UNEXPECTED_ANSWER, "The zero files' space isn't free again")
                }
                report(Progress.ZERO_FILES_GONE)
            }
            part("F15") {
                if (router.setting(Router.KMWAN_SIM) != kmwan) {
                    throw RouterException(Problem.UNEXPECTED_ANSWER, "${Router.KMWAN_SIM} isn't as before Churn")
                }
                report(Progress.CONNECTION_CHECK_BACK)
            }
            part("F16") {
                val esimImei = router.esimImei()
                if (esimImei == null) {
                    report(Progress.NO_ESIM_IMEI)
                } else if (esimImei != start.factory.imei1) {
                    throw RouterException(
                        Problem.UNEXPECTED_ANSWER,
                        "${Router.ESIM_IMEI} doesn't hold the factory IMEI 1 after restore.sh",
                    )
                } else {
                    report(Progress.ESIM_IMEI_FACTORY)
                }
            }
            part("F11") {
                val left = listOfNotNull(
                    router.churnChains().takeIf { it.isNotEmpty() }?.joinToString(" "),
                    Router.FIREWALL.takeIf { router.firewallFile() != null },
                )
                if (left.isNotEmpty()) {
                    throw RouterException(Problem.UNEXPECTED_ANSWER, "Churn's rules left: ${left.joinToString(", ")}")
                }
                report(Progress.FIREWALL_GONE)
            }
            // Before setting the router up again deletes the log's file, with what logread wrote since restore.sh. Kept
            // only in memory.
            part("H10", "H11") { numbers = cardNumbers(start, logFile) }
            part { setUp(start) }
        } catch (e: Exception) {
            // As far as the router lets it: one that doesn't answer, or whose radio isn't off, waits for setUpAgain.
            runCatching {
                checkRadioOff()
                setUp(start)
                save(null)
                report(Progress.SET_UP_AGAIN)
            }
            throw e
        }
        testing = emptyList()
        save(null)
        report(Progress.SET_UP_AGAIN)
        clear(start, numbers, random)
        report(Progress.REMOVAL_PASSED)
    }

    /**
     * Sets the router up again as it was before a test that stopped, [start], once the router has started and its radio
     * is off: it may have been switched off and on since. [save] then gets null.
     */
    fun setUpAgain(start: RemovalStart, save: (RemovalStart?) -> Unit) {
        turnAirplaneModeOn()
        waitForStart()
        waitForRadioOff()
        setUp(start)
        save(null)
        report(Progress.SET_UP_AGAIN)
    }

    /**
     * Clears the SIM history as step 3 does, with the router set up again as [start] says it was. restore.sh deleted
     * the zero files, so the overwrite fills all of the free space, about 2.9 GB, and takes minutes. Afterwards, those
     * of [numbers] that no file holds any more must be nowhere on the partition. Then it clears again, with a probe of
     * made-up digits from [random] left before.
     */
    private fun clear(start: RemovalStart, numbers: List<String>, random: SecureRandom) {
        val reserve = router.overlay()?.reserve
        // A clearing writes GL's card files only if they name an earlier card, which they don't once the router is set
        // up again, so the test writes them again unchanged, as a clearing would.
        part("H20") {
            val modes = router.cardFileModes()
            if (modes.isEmpty()) {
                report(Progress.NO_CARD_FILES)
            } else {
                router.rewriteCardFiles()
                val after = router.cardFileModes()
                modes.forEach { (path, mode) ->
                    val now = after[path] ?: "gone"
                    if (now != mode) {
                        throw RouterException(
                            Problem.UNEXPECTED_ANSWER,
                            "${path.substringAfterLast('/')} was $mode before a write, $now after it",
                        )
                    }
                }
                report(Progress.CARD_FILE_MODES_KEPT)
            }
        }
        // What setting the router up again left there.
        val esimImei = router.esimImei()
        // The overwrite prints nothing until it ends, and a connection that closes meanwhile fails the command, as
        // does a fill that leaves free space.
        part("H17", "H21") {
            report(Progress.CLEARING_HISTORY)
            router.clearHistory(keep(start), esimImei = Imei.random(random, start.factory).imei1)
            report(Progress.CONNECTION_KEPT)
        }
        part("H25") {
            val after = router.esimImei()
            if (esimImei == null) {
                report(Progress.NO_ESIM_IMEI)
            } else if (after == null || after == esimImei || !Imei.isValid(after) ||
                Imei.tac(after) != Imei.tac(start.factory.imei1)
            ) {
                throw RouterException(
                    Problem.UNEXPECTED_ANSWER,
                    "${Router.ESIM_IMEI} doesn't hold a new IMEI with the factory TAC after the clearing",
                )
            } else {
                report(Progress.ESIM_IMEI_NEW)
            }
        }
        // ext4's reserve, which the overwrite sets to 0 while it fills the partition.
        part("H13") {
            val after = router.overlay()?.reserve
            if (reserve == null || after != reserve) {
                throw RouterException(
                    Problem.UNEXPECTED_ANSWER,
                    "reserved_clusters is $after after the clearing, $reserve before it",
                )
            }
            report(Progress.RESERVE_BACK)
        }
        // GL may save them while the overwrite fills the partition, and a save that finds it full could cut one short.
        part("H14") {
            val broken = router.cardFiles().values.count { it == null }
            if (broken > 0) {
                throw RouterException(Problem.UNEXPECTED_ANSWER, "$broken of GL's card files don't parse any more")
            }
            report(Progress.CARD_FILES_PARSE)
        }
        // The overwrite deletes zero files, 64 MB each, until 512 MB are free, of which GL may have taken some since.
        part("H15") {
            val free = router.overlayFreeKb()
            if (free !in KEPT_FREE_KB - FREE_SLACK_KB until KEPT_FREE_KB + ZERO_FILE_KB) {
                throw RouterException(Problem.UNEXPECTED_ANSWER, "${free / 1024} MB are free after the clearing")
            }
            // Their folder, with no fill files or folder of the journal's turnover left: what isn't free any more went
            // into the zero files.
            if (router.zeroFiles().count != 1) {
                throw RouterException(
                    Problem.UNEXPECTED_ANSWER,
                    "No folder of zero files, or fill files or a turnover's folder are left",
                )
            }
            report(Progress.ZEROS_KEEP_SPACE)
        }
        // The numbers that the clearing deleted, with their counts; null if the read of the partition can't be checked.
        var deleted: List<Pair<String, NumberCount>>? = emptyList()
        part("H10", "H11") {
            if (numbers.isNotEmpty()) {
                report(Progress.READING_PARTITION)
                val counts = router.countOnPartition(numbers)
                // The numbers that files hold are on the raw partition too, so a read that finds none of them failed.
                // If files hold none, as when no card is recorded and GL names none, a failed read can't be told.
                val held = counts.filter { it.files > 0 }
                if (held.isEmpty()) {
                    deleted = null
                    report(Progress.PARTITION_UNCHECKED)
                } else if (held.none { it.raw > 0 }) {
                    throw RouterException(
                        Problem.UNEXPECTED_ANSWER,
                        "The raw partition holds none of the ${held.size} numbers that its files hold",
                    )
                } else {
                    // Only the numbers that the clearing deleted count: GL rewrites the files that name the card in
                    // use, so old copies of those can be anywhere in the free space.
                    deleted = numbers.zip(counts).filter { (_, count) -> count.files == 0 }
                }
            }
        }
        deleted?.let { checked ->
            val (imsis, iccids) = checked.partition { (number, _) -> number.length == IMSI_LENGTH }
            part("H10") { checkGone(imsis, "IMSIs", Progress.IMSIS_GONE, Progress.NO_IMSIS) }
            part("H11") { checkGone(iccids, "ICCIDs", Progress.ICCIDS_GONE, Progress.NO_ICCIDS) }
        }
        // As step 3 writes Churn's record of the card anew before its clearing, which deletes eSIM records before its
        // overwrite.
        val probe = Probe(random)
        try {
            part("H22", "H23") { router.leaveProbe(probe.kept, probe.deleted, probe.before, probe.after) }
            clearAgain(start, random)
            countProbe(probe)
        } catch (e: Exception) {
            // As far as the router lets it: one that doesn't answer keeps the probe until the next removal test.
            runCatching { router.removeProbe() }
            throw e
        }
        part("H22", "H23") { router.removeProbe() }
        testing = emptyList()
    }

    /**
     * Clears the SIM history again, now with the zero files in place, as at every swap after the first: the overwrite
     * fills only the free space, about 512 MB, and turns ext4's journal over, and so takes about a minute.
     */
    private fun clearAgain(start: RemovalStart, random: SecureRandom) {
        var free = 0L
        var written = 0L
        var millis = 0L
        part("H15", "H16", "H21") {
            free = router.overlayFreeKb()
            val before = router.overlayWrittenKb()
            report(Progress.CLEARING_HISTORY)
            val started = now()
            val turnover = router.clearHistory(keep(start), esimImei = Imei.random(random, start.factory).imei1)
            millis = now() - started
            written = router.overlayWrittenKb() - before - turnover
        }
        // All of the free space and what ext4 writes to keep track of it, but not the zero files' space again. What
        // the journal's turnover wrote, which the overwrite measures, is left out.
        part("H15") {
            if (written !in free - FREE_SLACK_KB..free + WRITE_SLACK_KB) {
                throw RouterException(
                    Problem.UNEXPECTED_ANSWER,
                    "Clearing again wrote ${written / 1024} MB, with ${free / 1024} MB free",
                )
            }
            report(Progress.FREE_SPACE_FILLED)
        }
        part("H16") {
            if (millis >= MAX_CLEARING_MILLIS) {
                throw RouterException(Problem.UNEXPECTED_ANSWER, "Clearing again took ${millis / 1000} s")
            }
            report(Progress.CLEARED_QUICKLY)
        }
    }

    /**
     * Counts [probe] on the raw partition after the second clearing: the name of the file that is still there and what
     * it holds must be on it, but neither the name of the deleted file (H22) nor what the file held before (H23).
     */
    private fun countProbe(probe: Probe) {
        part("H22", "H23") {
            report(Progress.READING_PROBE)
            val numbers = listOf(probe.kept, probe.deleted) + probe.before + probe.after
            val raw = numbers.zip(router.countOnPartition(numbers)) { number, count -> number to count.raw }.toMap()
            // A read that misses what is still there would miss copies too.
            val missing = listOfNotNull(
                "name".takeIf { raw.getValue(probe.kept) == 0 },
                "lines".takeIf { probe.after.any { raw.getValue(it) == 0 } },
            )
            if (missing.isNotEmpty()) {
                throw RouterException(
                    Problem.UNEXPECTED_ANSWER,
                    "The raw partition doesn't hold the probe file's ${missing.joinToString(" and ")}",
                )
            }
            val names = raw.getValue(probe.deleted)
            val lines = probe.before.sumOf { raw.getValue(it) }
            // Both, also when one fails, so that each run measures both claims.
            if (names == 0) report(Progress.NAMES_GONE)
            if (lines == 0) report(Progress.OLD_CONTENT_GONE)
            if (names > 0 || lines > 0) {
                throw RouterException(
                    Problem.UNEXPECTED_ANSWER,
                    "The raw partition still holds ${copies(names)} of the deleted file's name (H22) and " +
                        "${copies(lines)} of the lines the file held before it was written anew (H23)",
                )
            }
        }
    }

    /**
     * Checks that the raw partition holds no copy of the [kind] that the clearing [deleted], with how often it holds
     * each, and reports [gone], or [none] if there were none to look for.
     */
    private fun checkGone(deleted: List<Pair<String, NumberCount>>, kind: String, gone: Progress, none: Progress) {
        if (deleted.isEmpty()) return report(none)
        val left = deleted.map { (_, count) -> count.raw }.filter { it > 0 }
        if (left.isNotEmpty()) {
            throw RouterException(
                Problem.UNEXPECTED_ANSWER,
                "The raw partition still holds ${left.size} of the ${deleted.size} $kind deleted, " +
                    copies(left.sum()),
            )
        }
        report(gone)
    }

    /**
     * The ICCIDs and IMSIs that GL's card files and logs name, with [logFile] the system log's file: IMEIs, which have
     * the TAC of the factory IMEIs or of those in [start], are left out.
     */
    private fun cardNumbers(start: RemovalStart, logFile: String?): List<String> {
        val tacs = listOf(start.factory, start.imeis).flatMap { listOf(it.imei1, it.imei2) }.map { it.take(8) }.toSet()
        return router.numbersInCardFilesAndLogs(logFile).filter { number ->
            // ICCIDs begin with 89, for telecommunications. MCCs, which IMSIs begin with, start at 001.
            if (number.length == IMSI_LENGTH) number.take(8) !in tacs && !number.startsWith("000")
            else number.startsWith("89")
        }.sorted()
    }

    /** [count] copies, in words. */
    private fun copies(count: Int) = if (count == 1) "1 copy" else "$count copies"

    /** Runs [part] of the test, which confirms the claims with the IDs [ids]. */
    private fun part(vararg ids: String, part: () -> Unit) {
        testing = ids.toList()
        part()
    }

    /** Sets the router up as [start] says it was, with the radio off, as it must be already. */
    private fun setUp(start: RemovalStart) {
        setUpFolder(start.factory, keep(start))
        start.card?.let(router::recordCard)
        if (router.imeis() != start.imeis) {
            router.writeImeis(start.imeis)
            checkRadioOff()
        }
        if (start.firewall && !router.firewallInPlace()) router.installFirewall()
        // Its restart reloads the network.
        if (start.connectionCheckOff && !router.simConnectionCheckOff()) {
            router.turnSimConnectionCheckOff()
            checkRadioOff()
        }
        start.version?.let(router::recordVersion)
    }

    /**
     * The ICCID of the card whose SIM history setting the router up again and the clearing keep, as setup keeps the
     * current card's: the recorded card's, since with both trays empty GL may name no card as the current one, or else
     * the card GL names.
     */
    private fun keep(start: RemovalStart) = start.card?.iccid ?: router.currentCardIccid()

    companion object {
        /** Debug builds have the removal test. */
        const val AVAILABLE = true

        /** How much less free space than the zero files took the overlay may have after restore.sh: 16 MB. */
        private const val FREE_SLACK_KB = 16_384

        /** The free space that the overwrite leaves, in kB: 512 MB. */
        private const val KEPT_FREE_KB = 524_288

        /** The size of each zero file, in kB: 64 MB. */
        private const val ZERO_FILE_KB = 65_536

        /** What ext4 writes besides the data at most, for its journal and the fill files' metadata, in kB: 64 MB. */
        private const val WRITE_SLACK_KB = 65_536

        /** How long a clearing with the zero files in place may take, in milliseconds: a minute and a half. */
        private const val MAX_CLEARING_MILLIS = 90_000

        /** How many digits an IMSI has, as an IMEI does; an ICCID has 18 to 20. */
        private const val IMSI_LENGTH = 15

        /** How many digits the eSIM manager names a record file by, the chip's EID. */
        private const val EID_LENGTH = 32

        /** How restore.sh's last line ends, which only a script that ran to its end prints. */
        const val LAST_LINE_END = "Airplane mode is on."

        /** [count] digits from [random]. */
        private fun digits(random: SecureRandom, count: Int) = (1..count).joinToString("") { "${random.nextInt(10)}" }
    }

    /**
     * The probe's made-up digits, from [random]: the names of the file that stays, [kept], and of the one deleted,
     * [deleted], as many digits as the eSIM manager's record files are named by, and the lines that the file held
     * [before] and holds [after], an ICCID and two IMEIs each, as Churn's record of a card holds them.
     */
    private class Probe(random: SecureRandom) {
        val kept = digits(random, EID_LENGTH)
        val deleted = digits(random, EID_LENGTH)
        val before = record(random)
        val after = record(random)

        private fun record(random: SecureRandom) =
            listOf("89" + digits(random, 17), digits(random, IMSI_LENGTH), digits(random, IMSI_LENGTH))
    }
}
