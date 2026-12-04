package id.churn

import org.json.JSONArray
import org.json.JSONObject

/** Runs commands with the router's shell. */
fun interface Shell {
    /** Runs [command] with [input] as its standard input and waits up to [timeoutSeconds] for it to end. */
    fun run(command: String, input: ByteArray?, timeoutSeconds: Long): Output

    /**
     * Like [run], for a command whose output the debug log leaves out: one that may hold a SIM's PIN, the user's VPN
     * settings or the time of day.
     */
    fun runPrivately(command: String, input: ByteArray?, timeoutSeconds: Long) = run(command, input, timeoutSeconds)
}

/** What a command printed, and its exit status (null if it reported none). */
class Output(val status: Int?, val stdout: ByteArray, val stderr: String) {
    val text get() = stdout.toString(Charsets.UTF_8)
}

/**
 * A part of GL's eSIM manager's log, [text], read when the log was [size] bytes long, its first bytes, up to 64, had
 * the MD5 sum [head], and the router's clock showed [clock], in seconds since 1970. The read took the log from
 * [start]: from where it was asked to, if the log began as before, or else from its beginning.
 */
class EsimLog(val clock: Long, val size: Long, val head: String, val start: Long, val text: String)

/** Why a step stopped. Nothing it did after the last confirmed answer is assumed done. */
enum class Problem {
    UNEXPECTED_ANSWER, RADIO_ON, SCHEDULED_REBOOT, IMEIS_NOT_KEPT, SLOT_NOT_SWITCHED, PROFILE_STILL_ENABLED,
    NO_CARD, NO_PROFILE_ON_CARD, SIM1_CARD, CARD_CHANGED, NOT_SET_UP, NOT_STARTED, KILL_SWITCH_OFF, NO_VPN, VPN_GONE,
    VPN_OFF, FIREWALL_NOT_LOADED, CHECK_FAILED, PROFILE_ENABLED, CARD_IN_TRAY, NOT_READY, LEAK, AIRPLANE_MODE_LEFT_ON,
    CONNECTION_CHECK_ON, NEWER_VERSION, LOCK_FAILED, NOT_ANSWERED,
}

/** [detail] is what the router said, for the log; it never holds a password. */
class RouterException(val problem: Problem, val detail: String? = null) :
    Exception(if (detail == null) problem.name else "${problem.name}: $detail")

/** The modem's answer to an AT command: the lines before the final `OK`, without the command's echo. */
class AtAnswer(val lines: List<String>) {

    /** The rest of the first line that starts with [prefix], such as `+CFUN:`, trimmed. */
    fun after(prefix: String) = lines.firstOrNull { it.startsWith(prefix) }?.substring(prefix.length)?.trim()

    companion object {
        /**
         * The answer to [command] that [output] holds; null unless it ends with `OK`, as every accepted answer must.
         * For a while after power-on the modem repeats each command before its answer, as GL's channel to the cards
         * always does, so a first line that is [command] is left out.
         */
        fun parse(command: String, output: String): AtAnswer? {
            val lines = output.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.lastOrNull() != "OK") return null
            val answer = lines.dropLast(1)
            return AtAnswer(if (answer.firstOrNull() == command) answer.drop(1) else answer)
        }
    }
}

/** A setting that slot 2 can take: its card is in the SIM 2 tray or the built-in eSIM. */
enum class Slot2(val type: Int) { SIM2(0), ESIM(1) }

/** Whether the router has a WireGuard tunnel that [Router.vpnSetUp] counts, and if so, whether one is switched on. */
enum class Vpn { NONE, OFF, ON }

/** A card that answers in slot 2. */
sealed interface Slot2Card {

    /** A card without an enabled profile: the built-in eSIM, or an eSIM adapter card, with all profiles disabled. */
    data object NoProfile : Slot2Card

    /** A card with a real network's IMSI, by its ICCID as [Router.slot2Iccid] gives it. */
    data class Subscription(val iccid: String) : Slot2Card
}

/** GL's firmware version, the OpenWrt release it is built on, and the modem's model and firmware revision. */
data class Platform(val gl: String, val openwrt: String, val modem: String, val revision: String)

/**
 * A network interface as `ifstatus` gives it: whether it is [up], and the network device it uses, [device], which
 * OpenWrt's netifd names only while the interface is up.
 */
data class InterfaceStatus(val up: Boolean, val device: String?)

/**
 * The file system mounted on `/overlay`: its [device], as `/proc/mounts` names it, its [type], and the blocks that
 * ext4 keeps back from it, [reserve], or null without ext4's `reserved_clusters` file for it.
 */
data class Overlay(val device: String, val type: String, val reserve: Long?)

/**
 * The flash's own estimates of its wear, its `life_time` and `pre_eol_info` in the eMMC standard. [lifeTime] holds, for
 * each of its two kinds of blocks, the share of its life used, from 1 for up to 10% to 10 for up to 100%, and 11 once
 * past it. [preEol] says how many of its spare blocks are used: 1 for a normal number, 2 for 80%, 3 for 90%. 0 stands
 * for no estimate.
 */
data class FlashWear(val lifeTime: List<Int>, val preEol: Int)

/**
 * An entry of a folder as `ls -ln` lists it: its [mode], such as `-rw-------`, the user ID of its owner, [uid], its
 * [size] in bytes and its [name].
 */
data class FolderEntry(val mode: String, val uid: Int?, val size: Long?, val name: String)

/**
 * Churn's link to the zero files and what tools make of it: where it leads, [target], how many kB `du` counts in
 * Churn's folder, [folderKb], and the paths of the link or the zero files that `sysupgrade -l` lists, [kept], as a
 * firmware upgrade that keeps settings would keep them.
 */
data class ZerosLink(val target: String, val folderKb: Long, val kept: List<String>)

/**
 * Churn's zero files in `/overlay`: [count] says how many of their folder and of the fill files that a clearing that
 * stopped left there are, and [kb] how much space they take.
 */
data class ZeroFiles(val count: Int, val kb: Long)

/** How often a number is on the overlay's raw partition, [raw], and in the files on it, [files]. */
data class NumberCount(val raw: Int, val files: Int)

/**
 * A program listening on the UDP [port], as `netstat` names it, the user ID it runs as, and the file that dnsmasq
 * reads its servers from, or null for none.
 */
data class DnsServer(val port: Int, val program: String, val uid: Int?, val serversFile: String?)

/** What a counter of the leak watch counted: [packets], and their [bytes] from the start of the IP header. */
data class Count(val packets: Long, val bytes: Long)

/**
 * The SIM's traffic as the leak watch reads it at one moment: the packets each of the SIM's data interfaces sent, by
 * its name and index, such as `rmnet_data0:12`, [sent]; what the leak watch's counters in the router's firewall
 * counted of the packets that tried to leave over the SIM, before Churn's rules, [tried], and of those that got past
 * them, over IPv4, [passed4], and over IPv6, [passed6]; the bytes that each WireGuard interface sent to its peers, by
 * its name and index, without their IP and UDP headers, read right before the counters, [wireguardBefore], and right
 * after them, [wireguardAfter]; and the fragments that the router made of packets since it started, [fragments].
 *
 * The interfaces' counts are read first: a packet passes the firewall before it leaves, so every packet they counted
 * that passed the firewall was counted there too. WireGuard counts a packet once the firewall has passed it on, so
 * [wireguardBefore] holds no more of WireGuard's packets than the counters, and [wireguardAfter] all of those they
 * hold.
 */
data class SimTraffic(
    val sent: Map<String, Long>,
    val tried: Count,
    val passed4: Count,
    val passed6: Count,
    val wireguardBefore: Map<String, Long>,
    val wireguardAfter: Map<String, Long>,
    val fragments: Long,
)

/**
 * When WireGuard last completed a handshake with any of its peers, in seconds since 1970 as `wg show` gives it, or 0
 * for never, [handshake]; and chrony's reference, by its ID in hex, such as `C000027B`, [clockSource], and when chrony
 * last updated the clock from it, [clockUpdate], as `chronyc -c tracking` gives them. Both are times of day, which the
 * debug log leaves out.
 */
data class TunnelClock(val handshake: Long, val clockSource: String, val clockUpdate: String)

/** A card, by its ICCID's digits, and the IMEIs Churn gives it. */
data class Card(val iccid: String, val imeis: ImeiPair)

/**
 * Churn's files on the router; null where a file is missing. [card] is the card step 3 last gave IMEIs, and [version]
 * the version code of the app whose step 3 did so.
 */
class ChurnFolder(val factory: ImeiPair?, val card: Card?, val version: Int? = null) {

    /** A folder with the factory IMEIs counts as set up. */
    val complete get() = factory != null

    /**
     * Whether an app older than [version] ran the last swap, so that what [version] added or changed may be missing
     * until the next swap's step 3. A folder without a version, as before the first swap, counts as version 1.
     */
    fun olderThan(version: Int) = (this.version ?: 1) < version

    /** Whether an app newer than [version] ran the last swap. */
    fun newerThan(version: Int) = (this.version ?: 1) > version

    /** Whether the card with [iccid] (digits only) is the recorded card, and [imeis] are its pair. */
    fun isRecorded(iccid: String, imeis: ImeiPair) = card == Card(iccid, imeis)

    companion object {

        /**
         * The factory IMEIs that setup records, on a router without Churn's folder whose modem has [modem]. If those
         * are [written], the IMEIs Churn last wrote, the folder was lost after Churn changed the IMEIs, and the
         * phone's [copy] of the factory IMEIs, kept with [written], goes back. Otherwise, or without a copy, the
         * modem's IMEIs count as the factory ones.
         */
        fun factoryAtSetup(modem: ImeiPair, written: ImeiPair?, copy: ImeiPair?) =
            copy?.takeIf { modem == written } ?: modem
    }
}

/**
 * The router operations Churn needs, with the commands of development.md. Every answer is checked; anything
 * unexpected throws [RouterException].
 */
class Router(private val shell: Shell) {

    fun airplaneMode() = uci(AIRPLANE_MODE) == "1"

    /** Turns airplane mode [on] or off, also for later power-ons, and reads the setting back. */
    fun setAirplaneMode(on: Boolean) = uciSet(AIRPLANE_MODE, if (on) "1" else "0")

    /** The modem's radio state, `+CFUN:`: 1 on, 4 off. */
    fun radio() = at("AT+CFUN?").after("+CFUN:")?.toIntOrNull() ?: throw unexpected("AT+CFUN?")

    fun imeis() = ImeiPair(readImei(item = 7), readImei(item = 11))

    /** Writes both IMEIs, saves them to the modem's flash and reads them back. */
    fun writeImeis(pair: ImeiPair) {
        require(Imei.isValid(pair.imei1) && Imei.isValid(pair.imei2))
        at("AT+EGMR=1,7,\"${pair.imei1}\"")
        at("AT+EGMR=1,11,\"${pair.imei2}\"")
        // Without it, a power-off soon after the write brings the earlier IMEIs back.
        at("AT+QPRTPARA=1")
        if (imeis() != pair) throw RouterException(Problem.IMEIS_NOT_KEPT)
    }

    fun slot2(): Slot2 {
        val type = at("AT+QSIMTYPE=\"slot2\"").after("+QSIMTYPE:")?.substringAfter(',')?.toIntOrNull()
        return Slot2.entries.firstOrNull { it.type == type } ?: throw unexpected("AT+QSIMTYPE")
    }

    fun setSlot2(slot2: Slot2) = setFeatureConfig(
        """{"location_id":"${locationId()}","bus":"cpu","slot":2,"data":{"failover":{"slot_type":""" +
            """[{"type":0,"slot":1},{"type":${slot2.type},"slot":2}]}}}""",
    )

    /** The active SIM slot, as GL reports it. */
    fun activeSlot() = uci("network.modem_cpu.dds_id")

    /** Makes [slot], 1 or 2, the active slot. [slot2] must be slot 2's current setting. */
    fun activateSlot(slot: Int, slot2: Slot2) {
        require(slot in 1..2)
        setFeatureConfig(
            """{"location_id":"${locationId()}","bus":"cpu","data":{"failover":""" +
                """{"current_sim":$slot,"esim2_enable":${slot2 == Slot2.ESIM}}}}""",
        )
    }

    /**
     * Slot 2's ICCID as the modem gives it, with a trailing `F` for 19 digits and most likely two for 18; null if the
     * card doesn't answer.
     */
    fun slot2Iccid() = slot2Answer("AT+ICCID")?.after("+ICCID:")?.takeIf { it.matches(Regex("[0-9A-Fa-f]{18,20}")) }

    /** Slot 2's IMSI; null if the card doesn't answer. */
    fun slot2Imsi() = slot2Answer("AT+CIMI")?.lines?.firstOrNull { it.matches(Regex("[0-9]{6,15}")) }

    /**
     * The card in slot 2; null if none answers. A card counts as one without an enabled profile if its IMSI is no
     * real network's, or if it shows the built-in eSIM's placeholder ICCID. Its ICCID may then be the same on every
     * such card, which would give them all the same IMEIs.
     */
    fun slot2Card(): Slot2Card? {
        val iccid = slot2Iccid() ?: return null
        if (iccid == PLACEHOLDER_ICCID) return Slot2Card.NoProfile
        val imsi = slot2Imsi() ?: return null
        return if (imsi[0] in NO_NETWORK) Slot2Card.NoProfile else Slot2Card.Subscription(iccid)
    }

    /**
     * Whether a card is in the SIM 1 tray, which Churn never uses. The modem answers for it while slot 2 is the
     * active slot, in airplane mode too.
     */
    fun cardInSim1Tray(): Boolean {
        val answer = atCard(slot = 1, "AT+CPIN?") ?: return false
        // Any PIN state counts: a card locked with a PIN is in the tray all the same.
        if (answer.after("+CPIN:") == null) throw unexpected("AT+CPIN?")
        return true
    }

    /**
     * Asks GL's eSIM manager to disable the profile with [iccid], given as [slot2Iccid] returns it. Returns its answer,
     * or curl's error, for the log, with long numbers such as ICCIDs left out.
     */
    fun disableProfile(iccid: String): String {
        require(iccid.matches(Regex("[0-9A-Fa-f]{18,20}")))
        val request = """{"txId":"1","method":"disable","iccid":"$iccid"}"""
        val output = run(
            locked("curl -sS -m 60 -H 'Content-Type: application/json' -d ${quote(request)} $ESIM_API"),
            timeoutSeconds = 70,
        )
        val answer = (output.text + " " + output.stderr).trim().replace(Regex("[0-9A-Fa-f]{15,}"), "…").take(300)
        return "$ESIM_API: $answer"
    }

    /**
     * What GL's eSIM manager's log gained since a read found it [from] bytes long and its first bytes, up to 64, of
     * the MD5 sum [head], or all of it if it was emptied since; if that is more than [max] bytes, only the lines in
     * its last [max] bytes. The debug log copies these lines (development.md, "The debug log"), but not the command's
     * output, which names profiles by ICCID and holds the time of day.
     */
    fun esimLog(from: Long, head: String, max: Int): EsimLog {
        require(head.matches(MD5) || head.isEmpty())
        val log = "$ESIM/log.txt"
        // The log only grows until it is emptied, so a log that begins as before still holds what was read before.
        val output = runPrivately(
            "date +%s; s=$(wc -c < $log) || s=0; h=$(dd if=$log bs=1 count=${minOf(from, 64)} 2>/dev/null | md5sum); " +
                "g=$(dd if=$log bs=64 count=1 2>/dev/null | md5sum); o=$from; " +
                "[ \${h%% *} = ${quote(head)} ] && [ \$s -ge \$o ] || o=0; echo \$s \${g%% *} \$o; n=$((s - o)); " +
                "[ \$n -le $max ] || n=$max; [ \$n -eq 0 ] || tail -c \$n $log",
        )
        val lines = output.text.split('\n', limit = 3)
        val clock = lines[0].trim().toLongOrNull()
        val numbers = lines.getOrElse(1) { "" }.split(' ')
        val size = numbers[0].toLongOrNull()
        val start = numbers.getOrNull(2)?.toLongOrNull()
        val md5 = numbers.getOrNull(1)?.takeIf { it.matches(MD5) }
        if (clock == null || size == null || start == null || md5 == null) throw unexpected("GL's eSIM manager's log")
        val text = lines.getOrElse(2) { "" }
        return EsimLog(
            clock = clock,
            size = size,
            head = md5,
            start = start,
            // The cut leaves a part of a line, which could hold a part of an ICCID.
            text = if (size - start > max) text.substringAfter('\n', missingDelimiterValue = "") else text,
        )
    }

    /**
     * The last 20 lines of GL's eSIM manager's log, and when the log was last written, in seconds since 1970; null
     * for an empty log. Read privately: the lines can name profiles, and the time is the time of day.
     */
    fun esimLogEnd(): Pair<List<String>, Long>? {
        val log = "$ESIM/log.txt"
        val output = runPrivately("[ -s $log ] || exit 3; date -r $log +%s; tail -n 20 $log")
        if (output.status == 3) return null
        val lines = output.text.lines()
        val written = lines[0].trim().toLongOrNull()
        if (output.status != 0 || written == null) throw unexpected("GL's eSIM manager's log")
        return lines.drop(1).map { it.trim() }.filter { it.isNotEmpty() } to written
    }

    /** The file system mounted on `/overlay`; null if none is. */
    fun overlay(): Overlay? {
        val output = run(OVERLAY)
        output.check("/proc/mounts")
        val fields = output.text.trim().split(' ')
        if (fields.size < 2) return null
        return Overlay(fields[0], fields[1], fields.getOrNull(2)?.toLongOrNull())
    }

    /** The files in `/etc` written in the last [minutes] minutes. */
    fun etcFilesWritten(minutes: Int): List<String> {
        // The debug log leaves the names out, in case one names a card. A file that GL replaces while find reads the
        // folder makes find fail, which doesn't matter here.
        val output = runPrivately("find /etc -type f -mmin -$minutes 2>/dev/null")
        return output.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The flash's estimates of its wear. */
    fun flashWear(): FlashWear {
        val output = run("cat $FLASH/life_time $FLASH/pre_eol_info")
        val match = FLASH_WEAR.matchEntire(output.text.trim()) ?: throw unexpected("The flash's wear", output)
        val (typeA, typeB, preEol) = match.destructured
        return FlashWear(listOf(typeA.toInt(16), typeB.toInt(16)), preEol.toInt(16))
    }

    /** The firmware and the modem the router runs. */
    fun platform(): Platform {
        val versions = run("cat /etc/glversion && grep '^DISTRIB_RELEASE=' /etc/openwrt_release").text.lines()
        val gl = versions.getOrNull(0)?.trim()?.takeIf { it.matches(VERSION) } ?: throw unexpected("/etc/glversion")
        val openwrt = versions.getOrNull(1)?.trim()?.removePrefix("DISTRIB_RELEASE=")?.removeSurrounding("'")
            ?.takeIf { it.matches(VERSION) } ?: throw unexpected("/etc/openwrt_release")
        // The maker and the model, then the firmware revision.
        val ati = at("ATI").lines
        val revision = ati.lastOrNull()?.takeIf { it.startsWith("Revision:") }?.substringAfter(':')?.trim()
        val modem = ati.dropLast(1).joinToString(" ")
        if (revision == null || !revision.matches(VERSION) || !modem.matches(Regex("[A-Za-z0-9 ._-]{1,40}"))) {
            throw unexpected("ATI")
        }
        return Platform(gl, openwrt, modem, revision)
    }

    /** Those of the commands [names] that the router's shell doesn't find. */
    fun missingCommands(names: List<String>): List<String> {
        require(names.all { it.matches(Regex("[a-z0-9_]+")) })
        val output = run("for c in ${names.joinToString(" ")}; do command -v \$c >/dev/null || echo \$c; done")
        val missing = output.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (output.status != 0 || !names.containsAll(missing)) throw unexpected("command -v", output)
        return missing
    }

    fun uptimeSeconds() = run("cat /proc/uptime").text.substringBefore(' ').toDoubleOrNull()
        ?: throw unexpected("/proc/uptime")

    /** The ID Linux gives the router's current run at power-on, a new one each time. */
    fun bootId() = run("cat $BOOT_ID").text.trim().takeIf { it.matches(UUID) } ?: throw unexpected(BOOT_ID)

    fun scheduledReboot() = uci(SCHEDULED_REBOOT) == "1"

    /**
     * Whether GL's VPN client has a WireGuard tunnel set up, as development.md describes it: a rule in GL's route
     * policy that sends traffic through an existing WireGuard interface. Other tunnel types are untested, so they
     * don't count. Whether the tunnel is switched on or up doesn't count either.
     */
    fun vpnSetUp() = vpnInterfaces().isNotEmpty()

    /**
     * Whether a tunnel that [vpnSetUp] counts is switched on in GL's VPN dashboard, which sets its rule's `enabled` to
     * `1`, and to `0` when it is switched off. Whether it is up doesn't count.
     */
    fun vpn(): Vpn {
        val tunnels = vpnTunnels()
        return when {
            tunnels.isEmpty() -> Vpn.NONE
            tunnels.any { it.on } -> Vpn.ON
            else -> Vpn.OFF
        }
    }

    /** The network interfaces of the WireGuard tunnels that [vpnSetUp] counts, such as `wgclient1`. */
    fun vpnInterfaces() = vpnTunnels().map { it.via }

    /** A WireGuard tunnel that [vpnSetUp] counts: its network interface, and whether its rule is switched on. */
    private data class Tunnel(val via: String, val on: Boolean)

    private fun vpnTunnels(): List<Tunnel> {
        // The debug log leaves the settings out: GL's policies can name the user's devices or the sites they visit.
        val settings = runPrivately("uci -q show route_policy").text.lines()
            .associate { it.substringBefore('=') to it.substringAfter('=').removeSurrounding("'") }
        return settings.filterValues { it == "rule" }.keys
            .filter { settings["$it.via_type"] == "wireguard" }
            .mapNotNull { rule ->
                settings["$rule.via"]?.takeIf { it.matches(Regex("[A-Za-z0-9_]+")) }
                    ?.let { Tunnel(it, on = settings["$rule.enabled"] == "1") }
            }
            .filter { uci("network.${it.via}") == "interface" }
    }

    /**
     * How many routes the routing table [table] holds, as `ip route show` lists them. Only the count comes back, so
     * that the debug log gets none of the routes' addresses.
     */
    fun routeCount(table: String): Int {
        require(table.matches(Regex("[a-z0-9]+")))
        // For an empty table, ip says "Dump terminated" on its error output and exits with 2, but wc's status counts.
        val output = run("ip route show table $table | wc -l")
        return output.text.trim().toIntOrNull()?.takeIf { output.status == 0 } ?: throw unexpected("ip route", output)
    }

    /**
     * The network device of each default route in the main routing table, in the order of `ip route show`, or `-` for
     * one that names none. Only the devices come back, so that the debug log gets none of the routes' addresses.
     */
    fun defaultRouteDevices(): List<String> {
        val output = run(DEFAULT_ROUTE_DEVICES)
        output.check("ip route")
        return output.text.lines().map(String::trim).filter(String::isNotEmpty)
    }

    /** The mark that each WireGuard interface sends with, by interface, as `wg show` gives it, such as `0x8000`. */
    fun wireguardMarks(): Map<String, String> {
        val output = run("wg show all fwmark")
        output.check("wg")
        return output.text.lines().filter(String::isNotBlank).associate {
            val fields = it.trim().split(Regex("\\s+"))
            if (fields.size != 2) throw unexpected("wg", output)
            fields[0] to fields[1]
        }
    }

    /** The TCP ports that something listens on, as `netstat -lnt` lists them. */
    fun tcpPorts(): Set<Int> {
        val output = run("netstat -lnt")
        output.check("netstat")
        return output.text.lines().map { it.trim().split(Regex("\\s+")) }
            .filter { it.size >= 4 && it[0].startsWith("tcp") }
            .mapNotNull { it[3].substringAfterLast(':').toIntOrNull() }.toSet()
    }

    /**
     * Adds the leak watch's counters to the router's firewall, in a table of their own, in place of any that an
     * earlier watch left: of the packets that try to leave over the SIM, before Churn's rules, and of those that got
     * past them. A reload of GL's firewall changes only GL's table, so it keeps them (inferred), and a power-off
     * deletes them.
     */
    fun addLeakCounters() = run("nft -f -", LEAK_COUNTERS.toByteArray()).check("nft -f")

    /** Deletes the leak watch's counters. */
    fun removeLeakCounters() = run("nft delete table inet $LEAK_TABLE").check("nft delete table")

    /** The SIM's traffic as the leak watch reads it now, see [SimTraffic]. */
    fun simTraffic(): SimTraffic {
        val output = run(SIM_TRAFFIC)
        output.check("the SIM's traffic")
        val lines = output.text.lines().map(String::trim)
        fun matches(pattern: Regex) = lines.mapNotNull { pattern.matchEntire(it)?.groupValues }
        val indexes = matches(Regex("""(rmnet_data\d+)/ifindex (\d+)""")).associate { it[1] to it[2] }
        val sent = matches(Regex("""(rmnet_data\d+)/statistics/tx_packets (\d+)"""))
            .associate { it[1] to it[2].toLong() }
        val counts = lines.mapNotNull { LEAK_COUNTER.find(it)?.groupValues }
            .associate { it[3] to Count(it[1].toLong(), it[2].toLong()) }
        val fragments = matches(Regex("""fragments (\d+)""")).map { it[1].toLong() }
        if (sent.isEmpty() || sent.keys != indexes.keys || fragments.isEmpty()) {
            throw unexpected("the SIM's traffic", output)
        }
        fun count(name: String) = counts[name] ?: throw unexpected("nft list table inet $LEAK_TABLE", output)
        fun wireguard(at: String) = matches(Regex("""wireguard $at (\S+:\d*) (\d+)"""))
            .associate { it[1] to it[2].toLong() }
        return SimTraffic(
            sent.mapKeys { (name) -> "$name:${indexes[name]}" },
            count("tried"),
            count("passed4"),
            count("passed6"),
            wireguard("before"),
            wireguard("after"),
            fragments.sum(),
        )
    }

    /** WireGuard's latest handshake and chrony's reference, see [TunnelClock]. */
    fun tunnelClock(): TunnelClock {
        val what = "the tunnel's handshake and the clock"
        // An error names neither time.
        val output = runPrivately(TUNNEL_CLOCK)
        if (output.status != 0) throw unexpected(what)
        val lines = output.text.lines().map(String::trim)
        val handshake = lines.firstNotNullOfOrNull { Regex("""handshake (\d+)""").matchEntire(it) }
        val clock = lines.firstNotNullOfOrNull { Regex("""clock ([0-9A-Fa-f]{8}) ([0-9.]+)""").matchEntire(it) }
        if (handshake == null || clock == null) throw unexpected(what)
        return TunnelClock(handshake.groupValues[1].toLong(), clock.groupValues[1].uppercase(), clock.groupValues[2])
    }

    /** The names of the router's network devices, as `/sys/class/net` lists them. */
    fun networkDevices(): List<String> {
        val output = run("ls /sys/class/net")
        output.check("/sys/class/net")
        return output.text.lines().filter(String::isNotBlank)
    }

    /**
     * The bridge that the network device [name] is in, as `ip link show` names it after `master`: an empty string for
     * none, and null if there is no such device. Only the bridge comes back, so that the debug log doesn't get the
     * device's hardware address.
     */
    fun bridge(name: String): String? {
        require(name.matches(Regex("[A-Za-z0-9_.-]+")))
        val output = run(
            "l=\$(ip -o link show $name) || exit 3; " +
                "echo \"\$l\" | awk '{ for (i = 1; i < NF; i++) if (\$i == \"master\") print \$(i + 1) }'",
        )
        if (output.status == 3) return null
        val lines = output.text.lines().map(String::trim).filter(String::isNotEmpty)
        if (output.status != 0 || lines.size > 1) throw unexpected("ip link show $name", output)
        return lines.firstOrNull().orEmpty()
    }

    /**
     * Whether the network interface [name] is up, and the device it uses, as `ifstatus` gives them; null if there is no
     * such interface. Only these two fields come back, so that the debug log gets none of the interface's addresses,
     * such as its gateway's and its DNS servers'.
     */
    fun interfaceStatus(name: String): InterfaceStatus? {
        require(name.matches(Regex("[A-Za-z0-9_]+")))
        val output = run("s=\$(ifstatus $name) || exit 3; echo \"\$s\" | jsonfilter -e '@.up' -e '@.l3_device'")
        if (output.status == 3) return null
        val lines = output.text.lines().map(String::trim).filter(String::isNotEmpty)
        val up = lines.firstOrNull()?.toBooleanStrictOrNull()
        // While the interface is down its device is missing, and jsonfilter then exits with 1, as on our Mudi 7.
        if (up == null || output.status !in 0..1 || lines.size > 2) throw unexpected("ifstatus $name", output)
        return InterfaceStatus(up, device = lines.getOrNull(1))
    }

    /**
     * Whether GL's Enhanced Kill Switch is on, as development.md describes it: in GL's settings, and in the routing
     * rules in use, which follow the settings only at a network reload.
     */
    fun enhancedKillSwitch(): Boolean {
        // network.vpn_to_main is the rule at priority 9000.
        val ruleInUse = ipRules().any { it.startsWith("9000:") }
        return killSwitchSettings() && !ruleInUse
    }

    /** Whether GL's settings have the Enhanced Kill Switch on, whatever the routing rules in use. */
    fun killSwitchSettings() = uci(DEFAULT_POLICY) == "0" && uci(VPN_TO_MAIN) == null

    /** The routing rules in use, one per line as `ip rule show` lists them. */
    fun ipRules(): List<String> {
        val rules = run("ip rule show")
        rules.check("ip rule")
        return rules.text.lines().filter(String::isNotBlank)
    }

    /** Turns GL's Enhanced Kill Switch on, also for later power-ons, and checks that it is on. */
    fun turnEnhancedKillSwitchOn() {
        // Deleting the rule fails if it is already gone, which is fine: only the check afterwards counts.
        run(
            "uci set ${quote("$DEFAULT_POLICY=0")} && { uci -q delete ${quote(VPN_TO_MAIN)} || true; } && " +
                "uci commit route_policy && uci commit network && /etc/init.d/network reload",
            timeoutSeconds = 60,
        ).check("Enhanced Kill Switch")
        if (!enhancedKillSwitch()) throw RouterException(Problem.KILL_SWITCH_OFF)
    }

    /**
     * Whether Churn's firewall rules are in place: the file as the app would write it now, and its chains loaded. With
     * [earlierVersion], for a router that an earlier version of the app last set up, a file that differs counts too, as
     * that version's rules, which the next swap's step 3 replaces.
     */
    fun firewallInPlace(earlierVersion: Boolean = false): Boolean {
        val file = readFile(FIREWALL) ?: return false
        return (earlierVersion || file.contentEquals(firewallRules(dnsmasqUid()).toByteArray())) && firewallLoaded()
    }

    /** Churn's firewall rules as the file on the router holds them; null if the file isn't there. */
    fun firewallFile() = readFile(FIREWALL)?.toString(Charsets.UTF_8)

    /** The lines of the firewall rules in use, as `nft list ruleset` lists them, that hold any of [texts], trimmed. */
    fun firewallLines(vararg texts: String): List<String> {
        val output = run("nft list ruleset | grep -F" + texts.joinToString("") { " -e ${quote(it)}" })
        // 1: grep found no line.
        if (output.status != 0 && output.status != 1) throw unexpected("nft list ruleset", output)
        return output.text.lines().map(String::trim).filter(String::isNotEmpty)
    }

    /** The chains of Churn's rules that GL's firewall has in its table. */
    fun churnChains(): List<String> {
        val list = FIREWALL_CHAINS.joinToString("; ") { "nft list chain inet fw4 $it >/dev/null 2>&1 && echo $it" }
        return run(list).text.lines().map(String::trim).filter { it in FIREWALL_CHAINS }
    }

    /** Whether GL's firewall has all the chains of Churn's rules in its table. */
    fun firewallLoaded() =
        run(FIREWALL_CHAINS.joinToString(" && ") { "nft list chain inet fw4 $it >/dev/null" }).status == 0

    /**
     * Writes Churn's firewall rules, keeps them across firmware upgrades and has GL's firewall load them. Rules that
     * don't load are removed again, since at the next power-on GL's firewall might then load none of its own either.
     */
    fun installFirewall() {
        val rules = firewallRules(dnsmasqUid()).toByteArray()
        run("umask 022 && cat > $FIREWALL.new && mv $FIREWALL.new $FIREWALL", rules).check(FIREWALL)
        keepChurnFiles()
        // fw4 warns about GL's own options at every reload, so only its exit status counts.
        val reload = run("fw4 reload", timeoutSeconds = 60)
        if (reload.status != 0 || !firewallLoaded()) {
            run("rm -f $FIREWALL && fw4 reload", timeoutSeconds = 60)
            throw RouterException(Problem.FIREWALL_NOT_LOADED, (reload.text + " " + reload.stderr).trim().take(300))
        }
        if (!firewallInPlace()) throw unexpected(FIREWALL)
    }

    /**
     * Whether GL's connection check leaves the SIM alone: GL's settings have its member for the cellular interface
     * disabled, and its kernel module, kmwan, holds no member for a modem's interface. The module's pings leave past
     * Churn's firewall rules (development.md, "GL's connection check").
     */
    fun simConnectionCheckOff() = uci(KMWAN_SIM) == "1" && kmwanModemMembers().isEmpty()

    /**
     * The modem interfaces that kmwan holds members for, as GL's own scripts find them in [KMWAN_STATE]: each line that
     * holds `modem`, up to its first `:`. None without the file, which GL's scripts then don't write either.
     */
    fun kmwanModemMembers(): List<String> {
        val output = run("if [ -e $KMWAN_STATE ]; then cat $KMWAN_STATE; fi")
        output.check(KMWAN_STATE)
        return output.text.lines().filter { "modem" in it }.map { it.substringBefore(':').trim() }
    }

    /**
     * Turns GL's connection check off for the SIM, also for later power-ons, and checks that it is off. GL's setting is
     * saved first, once, so that restore.sh can put it back.
     */
    fun turnSimConnectionCheckOff() {
        // An empty line for no setting, which restore.sh then deletes again.
        if (readFile(KMWAN_COPY) == null) writeChurnFile("kmwan", ((uci(KMWAN_SIM) ?: "") + "\n").toByteArray())
        uciSet(KMWAN_SIM, "1")
        // So that the module drops the member it may hold. The restart reloads the network too, and its script calls a
        // function that kmwan.sh lacks, so only the check afterwards counts.
        run("/etc/init.d/kmwan restart", timeoutSeconds = 60)
        if (!simConnectionCheckOff()) throw RouterException(Problem.CONNECTION_CHECK_ON)
    }

    /**
     * GL's setting for its connection check over the SIM as Churn saved it before turning the check off, which
     * restore.sh puts back: `0`, or an empty string for none; null without a copy.
     */
    fun kmwanCopy() = readFile(KMWAN_COPY)?.toString(Charsets.UTF_8)?.lineSequence()?.firstOrNull()?.trim()

    /** The ICCID GL recorded for the active card, as GL stores it, or null if it recorded none. */
    fun currentCardIccid() = uci(MODEM_ICCID)?.takeIf { it.matches(Regex("[0-9A-Fa-f]{18,20}")) }

    /** Whether GL's system log to the flash is off, so no new SIM details are written to the flash. */
    fun flashLogOff() = uci(LOG_FILE) == null

    /**
     * Whether the router's Wi-Fi is on, as development.md describes it: one of GL's Wi-Fi networks is on in its
     * settings, on a radio that is on, or a wireless interface isn't down. GL's airplane mode leaves Wi-Fi as it is.
     * It reads both, so that the debug log shows each.
     */
    fun wifiOn(): Boolean {
        val output = run(WIFI_SETTINGS)
        output.check("uci show wireless")
        val settings = output.text.lines().filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=').removeSurrounding("'") }
        val radiosOff = settings.filterValues { it == "wifi-device" }.keys
            .filter { settings["$it.disabled"] == "1" }.map { it.removePrefix("wireless.") }
        val networkOn = settings.filterValues { it == "wifi-iface" }.keys
            .any { settings["$it.disabled"] != "1" && settings["$it.device"] !in radiosOff }
        val interfaces = run(WIRELESS_INTERFACES)
        interfaces.check("iw dev")
        // Only down was seen while Wi-Fi was off, so any other state counts as on.
        val interfaceUp = interfaces.text.lines().map(String::trim).filter(String::isNotEmpty)
            .any { it.substringAfter(' ', missingDelimiterValue = "") != "down" }
        return networkOn || interfaceUp
    }

    /**
     * GL's setting for its system log's file as Churn saved it before turning the log off, which restore.sh puts back;
     * null without a copy.
     */
    fun logFileCopy() = readFile("$CHURN/log_file")?.toString(Charsets.UTF_8)?.lineSequence()?.firstOrNull()?.trim()
        ?.takeIf { it.isNotEmpty() }

    /** Whether a file, a folder or a link is at [path]. */
    fun exists(path: String) = run("[ -e ${quote(path)} ]").status == 0

    /** The command lines of the `logread -f` processes, such as the one that writes GL's system log to its file. */
    fun logFollowers(): List<String> {
        val output = run(LOG_FOLLOWERS)
        // grep exits with 1 when no process matches.
        if (output.status != 0 && output.status != 1) throw unexpected("logread", output)
        return output.text.lines().filter(String::isNotBlank)
    }

    /**
     * Removes the record GL keeps of past SIMs on the flash: it turns GL's system log to the flash off (saving the
     * original setting first, so [restoreFactoryImeis] can put it back), deletes the log files, keeps only the card
     * with [keepIccid] in GL's card files and the eSIM manager's records, empties the eSIM log, puts [esimImei] in
     * place of the eSIM manager's own IMEI, and with [overwrite] overwrites the free space so that deleted copies can't
     * be read from the raw partition. [keepIccid] is a card's ICCID, with or without the `F`s the modem pads it with,
     * or null to keep none; GL records the current card again when it next goes online. A card file or eSIM record
     * that is there but doesn't parse stops the clearing. development.md, "Clearing the SIM history", explains what and
     * why. Returns the kB that the overwrite's turnover of ext4's journal wrote, which the removal test leaves out of
     * what the fill wrote, or 0 without [overwrite].
     */
    fun clearHistory(keepIccid: String?, esimImei: String, overwrite: Boolean = true): Long {
        require(Imei.isValid(esimImei))
        val keep = keepIccid?.let(::iccidKey)
        deleteLogs(turnFlashLogOff())
        pruneSimMap(SIM_MAP, keep)
        pruneApnHistory(APN_HISTORY, keep)
        pruneEsimRecords(keep)
        replaceEsimImei(esimImei)
        return if (overwrite) overwriteFreeSpace() else 0
    }

    /**
     * Turns GL's flash system log off and saves its original setting, unless it is already off. Returns the file the
     * log went to until now, or null if it was off.
     */
    private fun turnFlashLogOff(): String? {
        val current = uci(LOG_FILE) ?: return null
        // Saved once, so restore.sh can turn the log back on as it was.
        if (readFile("$CHURN/log_file") == null) writeChurnFile("log_file", (current + "\n").toByteArray())
        run("uci delete ${quote(LOG_FILE)} && uci commit system").check("turn the system log off")
        // Stops GL's logread from writing the file; an open file would keep its data on the flash after deletion.
        run("/etc/init.d/log reload").check("reload the log service")
        return current
    }

    /**
     * Deletes the system log's files, each with its `.old`: [SYS_LOG], the file that GL's setting named before Churn
     * turned the log off, as Churn's copy has it, and [current], the one the log went to until now. Each path is
     * quoted, so the log is deleted wherever the setting puts it.
     */
    private fun deleteLogs(current: String?) {
        val logs = listOfNotNull(SYS_LOG, logFileCopy(), current).filter(String::isNotEmpty).distinct()
        run("rm -f " + logs.joinToString(" ") { "${quote(it)} ${quote("$it.old")}" }).check("delete the system log")
    }

    /** Keeps only the object named by [keep] in GL's `sim_map.json`, which holds one object per ICCID. */
    private fun pruneSimMap(path: String, keep: String?) {
        val root = readCardFile(path) ?: return
        var removed = false
        for (key in root.keys().asSequence().toList()) {
            if (keep == null || iccidKey(key) != keep) {
                root.remove(key)
                removed = true
            }
        }
        if (removed) writeFile(path, pretty(root))
    }

    /** Keeps only the entry named by [keep] in the `apns` list of GL's `history_apn_database.json`. */
    private fun pruneApnHistory(path: String, keep: String?) {
        val root = readCardFile(path) ?: return
        val apns = root.optJSONArray("apns")
            ?: throw RouterException(Problem.UNEXPECTED_ANSWER, "$path has no apns list")
        val kept = JSONArray()
        for (i in 0 until apns.length()) {
            val entry = apns.optJSONObject(i) ?: continue
            if (keep != null && iccidKey(entry.optString("iccid")) == keep) kept.put(entry)
        }
        if (kept.length() != apns.length()) {
            root.put("apns", kept)
            writeFile(path, pretty(root))
        }
    }

    /**
     * Deletes the eSIM manager's record files that don't name [keep], and empties its log. A record that doesn't parse
     * stops the clearing, as a card file does.
     */
    private fun pruneEsimRecords(keep: String?) {
        for (file in esimRecordFiles()) {
            val content = readFile(file) ?: continue
            if (parseJson(content) == null) {
                // Named by its folder: the file's name is the chip's EID.
                throw RouterException(Problem.UNEXPECTED_ANSWER, "A record in $ESIM_RECORDS doesn't parse")
            }
            if (keep == null || !content.toString(Charsets.UTF_8).contains(keep)) {
                run("rm -f $file").check("remove an eSIM record")
            }
        }
        if (readFile("$ESIM/log.txt") != null) run(": > $ESIM/log.txt").check("empty the eSIM log")
    }

    /**
     * Puts [imei] in place of the IMEI that GL's eSIM manager keeps in [ESIM_IMEI], if the file is there: the modem's
     * IMEI 1 as it was when the eSIM manager last found the file missing (H24), so most likely an earlier card's.
     * Written as GL writes it, 15 digits without a line break.
     */
    private fun replaceEsimImei(imei: String) {
        if (readFile(ESIM_IMEI) != null) writeFile(ESIM_IMEI, imei.toByteArray())
    }

    /** The IMEI that GL's eSIM manager keeps, for the removal test; null without its file. Read privately. */
    fun esimImei(): String? = readFile(ESIM_IMEI)?.toString(Charsets.US_ASCII)?.trim()

    /**
     * Overwrites the overlay's free space with zeros, so that copies of deleted files left in it can't be read from
     * the raw partition, then turns ext4's journal over, so that it keeps no older copy of a deleted file's name.
     * Writes in small parts, each flushed to the flash, so the partition is full only briefly. On our Mudi 7 it took
     * about 3 minutes; the timeout allows for a slower flash. Returns the kB that the journal's turnover wrote.
     */
    private fun overwriteFreeSpace(): Long {
        val output = run(OVERWRITE_FREE_SPACE, timeoutSeconds = 900)
        output.check("overwrite the free space")
        return TURNOVER_WRITTEN.find(output.text)?.groupValues?.get(1)?.toLongOrNull()
            ?: throw unexpected("overwrite the free space", output)
    }

    /**
     * GL's card files and the eSIM manager's records, by path, each as JSON, or null if it doesn't parse; a file that
     * isn't there is left out. Read privately: they hold SIM PINs, APN passwords and activation codes.
     */
    fun cardFiles(): Map<String, JSONObject?> = (listOf(SIM_MAP, APN_HISTORY) + esimRecordFiles()).mapNotNull { path ->
        readFile(path)?.let { path to parseJson(it) }
    }.toMap()

    /**
     * The mode, owner and group of each of GL's card files, as `ls -ln` lists them, by path; a file that isn't there is
     * left out. Listed privately, since the times say when swaps ran.
     */
    fun cardFileModes(): Map<String, String> {
        val output = runPrivately("ls -lnA $CELLULAR")
        if (output.status != 0) throw unexpected(CELLULAR)
        return output.text.lines().map { it.trim().split(Regex("\\s+"), limit = 9) }
            .filter { it.size == 9 && "$CELLULAR/${it[8]}" in setOf(SIM_MAP, APN_HISTORY) }
            .associate { "$CELLULAR/${it[8]}" to "${it[0]} ${it[2]} ${it[3]}" }
    }

    /** Writes GL's card files again unchanged, as a clearing writes them, for the removal test. */
    fun rewriteCardFiles() {
        for (path in listOf(SIM_MAP, APN_HISTORY)) readFile(path)?.let { writeFile(path, it) }
    }

    /** The eSIM manager's record files, one per chip. */
    private fun esimRecordFiles() =
        // GL names each file by the chip's 32-digit id; other names are left alone rather than passed to the shell.
        run("find $ESIM_RECORDS -maxdepth 1 -type f 2>/dev/null").text.lines()
            .filter { it.matches(Regex("$ESIM_RECORDS/[A-Za-z0-9._-]+")) }

    /**
     * GL's card file at [path], or null if it isn't there. One that doesn't parse stops the clearing, since it may
     * still name earlier cards.
     */
    private fun readCardFile(path: String): JSONObject? {
        val content = readFile(path) ?: return null
        return parseJson(content) ?: throw RouterException(Problem.UNEXPECTED_ANSWER, "$path doesn't parse")
    }

    private fun parseJson(content: ByteArray) =
        runCatching { JSONObject(content.toString(Charsets.UTF_8)) }.getOrNull()

    /**
     * Writes [content] to [path], one of GL's own files rather than Churn's, through a copy that keeps the file's mode,
     * owner and group, which a new file wouldn't: `sim_map.json` holds SIM PINs.
     */
    private fun writeFile(path: String, content: ByteArray) =
        run("cp -p $path $path.new && cat > $path.new && mv $path.new $path", content).check(path)

    /** An ICCID without the trailing `F`s the modem pads one of 18 or 19 digits with, for comparing GL's forms. */
    private fun iccidKey(iccid: String) = iccid.trim().trimEnd('F', 'f')

    private fun pretty(json: JSONObject) = (json.toString(2) + "\n").toByteArray()

    /** Starts the shutdown. The router may close the connection before it answers. */
    fun powerOff() {
        runCatching { shell.run("poweroff", input = null, timeoutSeconds = 15) }
    }

    fun readChurnFolder(): ChurnFolder {
        val factory = readChurnLines("factory", IMEI, IMEI)?.let { ImeiPair(it[0], it[1]) }
        val card = readChurnLines("card", ICCID, IMEI, IMEI)?.let { Card(it[0], ImeiPair(it[1], it[2])) }
        val version = readChurnLines("version", VERSION_CODE)?.let { it[0].toInt() }
        return ChurnFolder(factory, card, version)
    }

    /** Churn's folder and the entries in it, as `ls` lists them; null without the folder. */
    fun churnFolderListing(): Pair<FolderEntry, List<FolderEntry>>? {
        // The debug log leaves the listing out: its times say when swaps ran.
        val output = runPrivately("[ -d $CHURN ] || exit 3; ls -lnd $CHURN && ls -lnA $CHURN")
        if (output.status == 3) return null
        val entries = output.text.lines().mapNotNull { line ->
            val fields = line.trim().split(Regex("\\s+"), limit = 9)
            fields.takeIf { it.size == 9 }?.let {
                FolderEntry(it[0], it[2].toIntOrNull(), it[4].toLongOrNull(), it[8].substringBefore(" -> "))
            }
        }
        val folder = entries.firstOrNull()
        if (output.status != 0 || folder?.name != CHURN) throw unexpected(CHURN)
        return folder to entries.drop(1)
    }

    /** Churn's link to the zero files; null without the link. */
    fun zerosLink(): ZerosLink? {
        val output = run(ZEROS_LINK)
        if (output.status == 3) return null
        val lines = output.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val kb = lines.getOrNull(1)?.toLongOrNull()
        if (output.status != 0 || kb == null) throw unexpected("The link to the zero files", output)
        return ZerosLink(lines[0], kb, lines.drop(2))
    }

    /** Churn's zero files, any fill files and any folder of the journal's turnover, after a sync. */
    fun zeroFiles(): ZeroFiles {
        val output = run(ZERO_FILES)
        val numbers = output.text.lines().mapNotNull { it.trim().toLongOrNull() }
        if (output.status != 0 || numbers.size != 2) throw unexpected("The zero files", output)
        return ZeroFiles(numbers[0].toInt(), numbers[1])
    }

    /**
     * The runs of 15 and of 18 to 20 digits, such as ICCIDs, IMSIs and IMEIs, in GL's card files, the eSIM manager's
     * records and log, and the system log's files at [logFile], if any. The router picks them out, since each of the
     * log's files can reach 128 MB, and the answer is read privately, since it names cards.
     */
    fun numbersInCardFilesAndLogs(logFile: String?): Set<String> {
        // The script reads a path per line, so a path with a line break can't be passed.
        val logs = listOfNotNull(logFile, logFile?.let { "$it.old" }).filter { '\n' !in it }
        val paths = listOf(SIM_MAP, APN_HISTORY, "$ESIM/log.txt") + esimRecordFiles() + logs
        val output = runPrivately(NUMBERS_IN_FILES, paths.joinToString("") { "$it\n" }.toByteArray())
        if (output.status != 0) throw unexpected("Reading the numbers in GL's files")
        return output.text.lines().filter { it.isNotEmpty() }.toSet()
    }

    /**
     * Has the router print [kb] kB of zeros and returns how many bytes came back, for the dry run's check of an answer
     * larger than the SSH connection's window (C11). Run privately, which keeps the zeros out of the debug log.
     */
    fun zerosRead(kb: Int): Int {
        val output = runPrivately("dd if=/dev/zero bs=1024 count=$kb 2>/dev/null")
        if (output.status != 0) throw unexpected("dd")
        return output.stdout.size
    }

    /**
     * How often each of [numbers] is on the overlay's raw partition and in the files on it, as a whole run of digits.
     * The router drops its block cache before it reads the partition, so that the reads come from the flash, and
     * again afterwards, since ext4 can make new blocks from cached ones, old data included. The numbers go to the
     * router as input, which the debug log leaves out, and only counts come back. Reading the 2.9 GB took about 33 s
     * on our Mudi 7.
     */
    fun countOnPartition(numbers: List<String>): List<NumberCount> {
        val output = run(COUNT_NUMBERS, numbers.joinToString("") { "$it\n" }.toByteArray(), timeoutSeconds = 900)
        val counts = output.text.lines().filter { it.isNotBlank() }.map { line ->
            val fields = line.trim().split(' ').mapNotNull { it.toIntOrNull() }
            if (fields.size != 2) throw unexpected("Counting the numbers on the partition", output)
            NumberCount(fields[0], fields[1])
        }
        if (output.status != 0 || counts.size != numbers.size) throw unexpected("Counting the numbers", output)
        return counts
    }

    /**
     * Leaves the removal test's probe in [PROBE], of made-up digits: a file named [kept] that held the lines [before]
     * and now holds [after], written anew through a new file as Churn's record of a card is, and one named [deleted],
     * deleted as the clearing deletes an eSIM record. It syncs before the delete, so that the directory's block with
     * both names reaches the flash and ext4's journal, and again at its end.
     */
    fun leaveProbe(kept: String, deleted: String, before: List<String>, after: List<String>) {
        // Digits only, which the shell takes as they are.
        require((listOf(kept, deleted) + before + after).all { it.matches(Regex("[0-9]+")) })
        val file = "$PROBE/$kept"
        run(
            "rm -rf $PROBE && mkdir $PROBE && printf '%s\\n' ${before.joinToString(" ")} > $file && " +
                ": > $PROBE/$deleted && sync && rm -f $PROBE/$deleted && " +
                "printf '%s\\n' ${after.joinToString(" ")} > $file.new && mv $file.new $file && sync",
        ).check(PROBE)
    }

    /** Deletes the removal test's probe, if it is there. */
    fun removeProbe() = run("rm -rf $PROBE").check(PROBE)

    /** The overlay's free space in kB, after a sync, as the free-space overwrite counts it. */
    fun overlayFreeKb(): Long {
        val output = run(OVERLAY_FREE)
        return output.text.trim().toLongOrNull()?.takeIf { output.status == 0 } ?: throw unexpected("df", output)
    }

    /**
     * The kB written to the overlay's partition since its file system was made, after a sync, as ext4 counts them in
     * `lifetime_write_kbytes`.
     */
    fun overlayWrittenKb(): Long {
        val output = run(OVERLAY_WRITTEN)
        val kb = output.text.trim().toLongOrNull()
        if (output.status != 0 || kb == null) throw unexpected("lifetime_write_kbytes", output)
        return kb
    }

    /** Records [card] in Churn's folder as the card step 3 last gave IMEIs. */
    fun recordCard(card: Card) = writeChurnFile(
        "card",
        "${card.iccid}\n${card.imeis.imei1}\n${card.imeis.imei2}\n".toByteArray(),
    )

    /** Records [version], an app's version code, in Churn's folder as that of the app whose step 3 last ran. */
    fun recordVersion(version: Int) = writeChurnFile("version", "$version\n".toByteArray())

    /** The lines of [name] in Churn's folder, one for each of [formats]; null if the file is missing. */
    private fun readChurnLines(name: String, vararg formats: Regex): List<String>? {
        val lines = readFile("$CHURN/$name")?.toString(Charsets.US_ASCII)?.lines()?.filter { it.isNotBlank() }
            ?: return null
        if (lines.size != formats.size || lines.zip(formats).any { (line, format) -> !line.matches(format) }) {
            throw RouterException(Problem.NOT_SET_UP, "$CHURN/$name")
        }
        return lines
    }

    /** Writes [content] to [name] in Churn's folder, unless the file holds it already. */
    fun updateChurnFile(name: String, content: ByteArray, executable: Boolean = false) {
        require(name.matches(Regex("[A-Za-z0-9._-]+")))
        if (!readFile("$CHURN/$name").contentEquals(content)) writeChurnFile(name, content, executable)
    }

    /** Writes [content] to [name] in Churn's folder, which only root can read. */
    fun writeChurnFile(name: String, content: ByteArray, executable: Boolean = false) {
        require(name.matches(Regex("[A-Za-z0-9._-]+")))
        val path = "$CHURN/$name"
        run(
            "umask 077 && mkdir -p $CHURN && chmod 700 $CHURN && cat > $path.new && " +
                "chmod ${if (executable) 700 else 600} $path.new && mv $path.new $path",
            content,
        ).check(path)
        if (!readFile(path).contentEquals(content)) throw unexpected(path)
    }

    /** Whether Churn's keep file lists [path], so that a firmware upgrade that keeps settings keeps it. */
    fun upgradeKeeps(path: String) = run("grep -qxF $path $KEEP_FILE").status == 0

    /**
     * Writes Churn's keep file, unless it holds [KEEP_LIST] already, so that a firmware upgrade that keeps settings
     * keeps Churn's folder, its firewall rules and the keep file itself. Then deletes the lines that earlier versions
     * of the app added to `/etc/sysupgrade.conf` instead, which GL's upgrades don't read (development.md, "Files on
     * the router").
     */
    fun keepChurnFiles() {
        val list = KEEP_LIST.toByteArray()
        if (!readFile(KEEP_FILE).contentEquals(list)) {
            run("umask 022 && cat > $KEEP_FILE.new && mv $KEEP_FILE.new $KEEP_FILE", list).check(KEEP_FILE)
            if (!readFile(KEEP_FILE).contentEquals(list)) throw unexpected(KEEP_FILE)
        }
        run(SYSUPGRADE_LINES_GONE).check(SYSUPGRADE)
    }

    /** The user ID GL's main DNS server runs as. */
    fun dnsmasqUid() = userId("dnsmasq") ?: throw unexpected("id -u dnsmasq")

    /** The ID of the user [name]; null if there is no such user. */
    fun userId(name: String): Int? {
        require(name.matches(Regex("[a-z_][a-z0-9_]*")))
        return run("id -u $name").text.trim().toIntOrNull()
    }

    /** What listens on UDP ports 53 and 2153, those of GL's two DNS servers, as development.md describes them. */
    fun dnsServers(): List<DnsServer> {
        val output = run(DNS_SERVERS)
        output.check("netstat")
        return output.text.lines().filter(String::isNotBlank).map { line ->
            val fields = line.split('|')
            val port = fields.first().toIntOrNull()
            if (fields.size != 4 || port == null) throw unexpected("netstat", output)
            DnsServer(port, fields[1], fields[2].toIntOrNull(), fields[3].ifEmpty { null })
        }
    }

    /** Runs Churn's restore script; returns what it printed. */
    fun restoreFactoryImeis(): String {
        val output = run("sh $CHURN/restore.sh", timeoutSeconds = 120)
        if (output.status != 0) throw unexpected("restore.sh", output)
        return output.text.trim()
    }

    /** An AT command through GL's `gl_modem`, under Churn's lock. */
    fun at(command: String): AtAnswer {
        val output = run(locked("gl_modem -B cpu AT ${quote(command)} </dev/null"))
        return AtAnswer.parse(command, output.text) ?: throw unexpected(command, output)
    }

    /**
     * An AT command to the card in [slot], sent the way GL's eSIM manager sends it to slot 2's card; null if the modem
     * reports no card there.
     */
    private fun atCard(slot: Int, command: String): AtAnswer? {
        require(command.matches(Regex("AT\\+[A-Z]+\\??")))
        val request = """{"cmd":"$command","sub_id":$slot,"source_flag":0,"timeout":30}"""
        val output = run(locked("ubus -t 35 call modem.CPU.AT get_result_AT ${quote(request)}"), timeoutSeconds = 45)
        val data = runCatching { JSONObject(output.text).getString("data") }.getOrNull()
            ?: throw unexpected(command, output)
        // 3GPP TS 27.007's error 10: SIM not inserted.
        if (data.lines().any { it.trim() == "+CME ERROR: 10" }) return null
        return AtAnswer.parse(command, data) ?: throw unexpected(command, output)
    }

    /** Null if slot 2's card doesn't answer [command]. A broken connection still throws. */
    private fun slot2Answer(command: String) = try {
        atCard(slot = 2, command)
    } catch (_: RouterException) {
        null
    }

    /**
     * The keys of `get_feature_config` whose entries hold `failover`. On our Mudi 7 that is only the modem's
     * `location_id`, which the slot switches name.
     */
    fun failoverKeys(): List<String> {
        val output = run("ubus -t 30 call cellular.modem get_feature_config '{}'", timeoutSeconds = 40)
        val config = runCatching { JSONObject(output.text) }.getOrNull()
            ?: throw unexpected("get_feature_config", output)
        return config.keys().asSequence().filter { config.optJSONObject(it)?.has("failover") == true }.toList()
    }

    /** The modem's `location_id`: the key of `get_feature_config` whose entry holds `failover`. */
    private fun locationId() = failoverKeys().firstOrNull()?.takeIf { it.matches(LOCATION_ID) }
        ?: throw unexpected("get_feature_config: no location_id")

    private fun setFeatureConfig(data: String) {
        val command = "ubus -t 30 call cellular.modem set_feature_config ${quote(data)}"
        val output = run(locked(command), timeoutSeconds = 40)
        val answer = runCatching { JSONObject(output.text) }.getOrNull()
        if (answer?.optBoolean("ok") == true) return
        // Which lock GL means is unknown. The one switch it refused so in our tests didn't happen (development.md,
        // "Switching SIM slots"), so a swap can ask again.
        if (answer?.optString("error") == "lock failed") throw RouterException(Problem.LOCK_FAILED)
        throw unexpected("set_feature_config", output)
    }

    /** The uci setting [key] as it is, for the router checks; null if it isn't set, as [uci] reads it. */
    fun setting(key: String) = uci(key)

    /**
     * The uci settings of the config or section [name], as `uci show` lists them, by key, each value without its
     * quotes; a list's values stay quoted between them.
     */
    fun settings(name: String): Map<String, String> {
        require(name.matches(Regex("[A-Za-z0-9_.-]+")))
        return run("uci -q show $name").text.lines().filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=').removeSurrounding("'") }
    }

    /**
     * The uci setting [key], or null if it isn't set. A read that fails for another reason, such as of a config that
     * doesn't load, throws instead of reading as unset.
     */
    private fun uci(key: String): String? {
        val output = run("uci get ${quote(key)}")
        if (output.status == 0) return output.text.trim()
        // From either output: the answer we have (U11) came from a terminal, which shows both.
        if ((output.text + output.stderr).trim() == UCI_NOT_FOUND) return null
        throw unexpected("uci get $key", output)
    }

    private fun uciSet(key: String, value: String) {
        val config = key.substringBefore('.')
        run("uci set ${quote("$key=$value")} && uci commit ${quote(config)}").check(key)
        if (uci(key) != value) throw unexpected(key)
    }

    private fun readFile(path: String): ByteArray? {
        val output = runPrivately("if [ -e $path ]; then cat $path; else exit 3; fi")
        return when (output.status) {
            0 -> output.stdout
            3 -> null
            // Only the error output: the file may name a card.
            else -> throw RouterException(Problem.UNEXPECTED_ANSWER, "$path: ${output.stderr.trim().take(300)}")
        }
    }

    private fun run(command: String, input: ByteArray? = null, timeoutSeconds: Long = 30) =
        shell.run(command, input, timeoutSeconds)

    private fun runPrivately(command: String, input: ByteArray? = null, timeoutSeconds: Long = 30) =
        shell.runPrivately(command, input, timeoutSeconds)

    private fun Output.check(what: String) {
        if (status != 0) throw unexpected(what, this)
    }

    private fun readImei(item: Int): String {
        val command = "AT+EGMR=0,$item"
        return at(command).after("+EGMR:")?.removeSurrounding("\"")?.takeIf { it.matches(Regex("[0-9]{15}")) }
            ?: throw unexpected(command)
    }

    private fun unexpected(what: String, output: Output? = null) = RouterException(
        Problem.UNEXPECTED_ANSWER,
        if (output == null) what else "$what: ${(output.text + " " + output.stderr).trim().take(300)}",
    )

    companion object {
        /** The ICCID slot 2 shows while it is on the built-in eSIM with no profile enabled. */
        const val PLACEHOLDER_ICCID = "89000123456789012341"

        /** The start of a test network's IMSI, which the built-in eSIM shows with no profile enabled. */
        const val TEST_NETWORK = "00101"

        /** The IMSI of GSMA TS.48's generic test profile, which the built-in eSIM shows with no profile enabled. */
        const val TEST_IMSI = "001010123456063"

        /**
         * The first digits of a country code that no real network's IMSI starts with: 0, which test networks such as
         * 001/01 use, and 1, which no country has. A 9eSIM adapter card shows 111111111111111.
         */
        private const val NO_NETWORK = "01"

        /** Churn's folder on the router. */
        const val CHURN = "/etc/churn"

        /** GL's airplane mode, `1` on and `0` off. */
        const val AIRPLANE_MODE = "glconfig.general.airplane_mode"

        /** GL's scheduled reboot, `1` on and `0` off. */
        const val SCHEDULED_REBOOT = "gl_timer.reboot.enable"

        /** What `uci get` answers for an option, section or config that isn't there, exiting with 1 (U11). */
        private const val UCI_NOT_FOUND = "uci: Entry not found"

        /** The form of a `location_id` that the slot switches put into their requests. */
        val LOCATION_ID = Regex("[A-Za-z0-9_]+")

        private val IMEI = Regex("[0-9]{15}")
        private val VERSION = Regex("[0-9A-Za-z][0-9A-Za-z.+_-]{0,39}")
        private val VERSION_CODE = Regex("[1-9][0-9]{0,8}")
        private val MD5 = Regex("[0-9a-f]{32}")
        private const val BOOT_ID = "/proc/sys/kernel/random/boot_id"
        private val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val ICCID = Regex("[0-9]{18,20}")

        /** Churn's firewall rules. GL's firewall, fw4, loads the files in this folder into its own table. */
        const val FIREWALL = "/etc/nftables.d/churn.nft"
        private val FIREWALL_CHAINS = listOf("churn_sim", "churn_route", "churn_dns")

        /** GL's setting that disables its connection check's member for the cellular interface, `1` for off. */
        const val KMWAN_SIM = "kmwan.modem_cpu.disabled"

        /** The members that GL's kmwan module holds, one per line, which GL's scripts write their changes to. */
        private const val KMWAN_STATE = "/proc/gl-kmwan/config"

        /** Churn's copy of [KMWAN_SIM] as GL had it. */
        private const val KMWAN_COPY = "$CHURN/kmwan"

        /**
         * Prints the network device of each default route in the main routing table, or `-` for one that names none,
         * as a route over several devices doesn't on its first line.
         */
        internal const val DEFAULT_ROUTE_DEVICES = "ip route show table main | awk '\$1 == \"default\" { d = \"-\"; " +
            "for (i = 2; i < NF; i++) if (\$i == \"dev\") d = \$(i + 1); print d }'"

        /**
         * GL's Wi-Fi settings without the networks' names and keys: each section of `wireless` that is a radio or a
         * network, with its type, and each one's `device` and `disabled` settings. grep exits with 1 when nothing
         * matches, as on a router without Wi-Fi settings.
         */
        internal val WIFI_SETTINGS = """
            uci -q show wireless | grep -E '^wireless\.[^.=]+(=wifi-(device|iface)|\.(device|disabled)=.*)${'$'}'
            [ ${'$'}? -le 1 ]
        """.trimIndent()

        /**
         * Each wireless interface that `iw dev` lists, which it does also while Wi-Fi is off, and its state from
         * `/sys/class/net`, such as `up` or `down`, separated by a space. Only the names come back, not the networks'
         * names and hardware addresses that `iw dev` lists with them.
         */
        internal val WIRELESS_INTERFACES = """
            w=${'$'}(iw dev) || exit 1
            for i in ${'$'}(echo "${'$'}w" | awk '${'$'}1 == "Interface" { print ${'$'}2 }'); do
            	echo "${'$'}i ${'$'}(cat "/sys/class/net/${'$'}i/operstate")"
            done
        """.trimIndent()

        /**
         * For each socket listening on UDP port 53 or 2153, its port, its program, the program's user ID, and for
         * dnsmasq started with a configuration file (`-C`) the file named there in `resolv-file`, separated by `|`.
         * Nothing in the loop reads its input, which is netstat's list, other than `read`.
         */
        internal val DNS_SERVERS = """
            netstat -lnup | while read -r proto _ _ local _ program; do
            	case "${'$'}proto ${'$'}local" in udp*:53 | udp*:2153) ;; *) continue ;; esac
            	pid=${'$'}{program%%/*}
            	conf=${'$'}(tr '\000' '\n' < /proc/${'$'}pid/cmdline | sed -n '/^-C${'$'}/{n;p;}')
            	uid=${'$'}(awk '/^Uid:/ { print ${'$'}2 }' /proc/${'$'}pid/status)
            	servers=${'$'}(sed -n 's/^resolv-file=//p' "${'$'}{conf:-/dev/null}")
            	echo "${'$'}{local##*:}|${'$'}{program#*/}|${'$'}uid|${'$'}servers"
            done 2>/dev/null | sort -u
        """.trimIndent()

        /**
         * Where Churn's link to the zero files leads, how many kB `du` counts in Churn's folder, and the paths of the
         * link or the zero files that `sysupgrade -l` lists, one per line.
         */
        internal val ZEROS_LINK = """
            [ -L $CHURN/zeros ] || exit 3
            readlink $CHURN/zeros || exit 1
            du -sk $CHURN 2>/dev/null | cut -f 1
            sysupgrade -l 2>/dev/null | grep -e '^$CHURN/zeros' -e '^/overlay/churn-zeros'
            true
        """.trimIndent()

        /**
         * How many of Churn's zero files' folder, of any fill files and of a folder of the journal's turnover there
         * are, and the kB they take.
         */
        internal val ZERO_FILES = """
            sync
            set -- /overlay/churn-zeros /overlay/churn-fill.* /overlay/churn-turnover
            n=0
            for f; do [ -e "${'$'}f" ] && n=${'$'}((n + 1)); done
            echo ${'$'}n
            du -sk "${'$'}@" 2>/dev/null | awk '{ kb += ${'$'}1 } END { print kb + 0 }'
        """.trimIndent()

        /** The overlay's free space in kB, as the free-space overwrite counts it. */
        internal val OVERLAY_FREE = "sync; df -k /overlay | awk 'END { print ${'$'}(NF - 4) - ${'$'}(NF - 3) }'"

        /** The kB written to the overlay's partition since its file system was made, after a sync. */
        internal val OVERLAY_WRITTEN = """
            sync
            dev=${'$'}(awk '${'$'}2 == "/overlay" { print ${'$'}1; exit }' /proc/mounts)
            cat /sys/fs/ext4/${'$'}{dev##*/}/lifetime_write_kbytes
        """.trimIndent()

        /**
         * Counts each number of its input, one per line, on the overlay's raw partition and in the files on it, as a
         * whole run of digits, and prints the two counts for each, in the input's order. The zero files hold only
         * zeros, so it skips them. The numbers stay in /tmp, which is in RAM, until it ends.
         */
        internal val COUNT_NUMBERS = """
            t=/tmp/churn-numbers
            trap 'rm -f ${'$'}t ${'$'}t.raw ${'$'}t.files' EXIT
            trap 'exit 1' HUP INT TERM PIPE
            (umask 077 && cat > ${'$'}t)
            dev=${'$'}(awk '${'$'}2 == "/overlay" { print ${'$'}1; exit }' /proc/mounts)
            [ -b "${'$'}dev" ] || exit 1
            sync
            echo 3 > /proc/sys/vm/drop_caches
            tr -cs '0-9' '\n' < ${'$'}dev | grep -x -F -f ${'$'}t > ${'$'}t.raw
            find /overlay -xdev -type f 2>/dev/null | grep -v '^/overlay/churn-zeros/' | while IFS= read -r f; do
            	tr -cs '0-9' '\n' < "${'$'}f"
            	echo
            done | grep -x -F -f ${'$'}t > ${'$'}t.files
            sync
            echo 3 > /proc/sys/vm/drop_caches
            awk '
            	FILENAME == ARGV[1] { n[++k] = ${'$'}0; next }
            	FILENAME == ARGV[2] { r[${'$'}0]++; next }
            	{ f[${'$'}0]++ }
            	END { for (i = 1; i <= k; i++) print r[n[i]] + 0, f[n[i]] + 0 }
            ' ${'$'}t ${'$'}t.raw ${'$'}t.files
        """.trimIndent()

        /**
         * Prints each run of 15 or of 18 to 20 digits in the files that its input names, a path per line, once, with
         * runs of digits as [COUNT_NUMBERS] counts them. A file that isn't there is left out.
         */
        internal val NUMBERS_IN_FILES = """
            while IFS= read -r f; do
            	[ -e "${'$'}f" ] || continue
            	tr -cs '0-9' '\n' < "${'$'}f"
            	echo
            done | grep -E '^([0-9]{15}|[0-9]{18,20})${'$'}' | sort -u
        """.trimIndent()

        /** The leak watch's table in the router's firewall, with its counters. */
        private const val LEAK_TABLE = "churn_watch"

        /**
         * The leak watch's table: counters of the packets that try to leave over the SIM, before Churn's rules at
         * priority 0, and of those that got past them, by IP version. Its chains only count and accept, which hands
         * each packet on to the next chain. The first two lines delete a table that an earlier watch left, in the
         * same change.
         */
        internal val LEAK_COUNTERS = """
            table inet $LEAK_TABLE
            delete table inet $LEAK_TABLE
            table inet $LEAK_TABLE {
            	chain tried {
            		type filter hook postrouting priority -1; policy accept;
            		oifname "rmnet_data*" counter comment "tried"
            	}
            	chain passed {
            		type filter hook postrouting priority 1; policy accept;
            		oifname "rmnet_data*" meta nfproto ipv4 counter comment "passed4"
            		oifname "rmnet_data*" meta nfproto ipv6 counter comment "passed6"
            	}
            }
        """.trimIndent() + "\n"

        /** A counter of the leak watch's table as `nft list table` lists it. */
        private val LEAK_COUNTER = Regex("""counter packets (\d+) bytes (\d+) comment "(\w+)"""")

        /**
         * Prints the index of each of the SIM's data interfaces and the packets it sent; the leak watch's table, with
         * the bytes that each WireGuard interface sent before and after it, by the interface's name and index, summed
         * over its peers, whose keys stay on the router; and the fragments that the router made of IPv4 and of IPv6
         * packets since it started.
         */
        internal val SIM_TRAFFIC = """
            cd /sys/class/net || exit 1
            awk 'FNR == 1 { print FILENAME, ${'$'}1 }' rmnet_data*/ifindex rmnet_data*/statistics/tx_packets
            wireguard() {
            	t=${'$'}(wg show all transfer) || exit 1
            	echo "${'$'}t" | awk -v at="${'$'}1" '
            		NF == 4 { tx[${'$'}1] += ${'$'}4 }
            		END { for (i in tx) { f = i "/ifindex"; x = ""; getline x < f; print "wireguard", at, i ":" x, tx[i] } }
            	'
            }
            wireguard before
            nft list table inet $LEAK_TABLE || exit 1
            wireguard after
            awk '
            	${'$'}1 != "Ip:" { next }
            	c { print "fragments", ${'$'}c; exit }
            	{ for (i = 2; i <= NF; i++) if (${'$'}i == "FragCreates") c = i }
            ' /proc/net/snmp
            awk '${'$'}1 == "Ip6FragCreates" { print "fragments", ${'$'}2 }' /proc/net/snmp6 2>/dev/null
            true
        """.trimIndent()

        /** Prints WireGuard's latest handshake with any peer, then chrony's reference, see [TunnelClock]. */
        internal val TUNNEL_CLOCK = """
            h=${'$'}(wg show all latest-handshakes) || exit 1
            c=${'$'}(chronyc -c tracking) || exit 1
            echo "${'$'}h" | awk '${'$'}3 > m { m = ${'$'}3 } END { print "handshake", m + 0 }'
            echo "${'$'}c" | awk -F, 'NR == 1 { print "clock", ${'$'}1, ${'$'}4 }'
        """.trimIndent()

        /** The kernel's folder for the eMMC flash, which holds its estimates of its wear. */
        private const val FLASH = "/sys/block/mmcblk0/device"

        /** How the kernel writes the flash's `life_time` and `pre_eol_info`, one after the other. */
        private val FLASH_WEAR = Regex("""0x([0-9a-f]{2}) 0x([0-9a-f]{2})\s+0x([0-9a-f]{2})""")

        /** The overlay's device and file system type, and the blocks that ext4 keeps back from it. */
        internal val OVERLAY = """
            # shellcheck disable=SC2046 # awk's two fields are split on purpose, and a missing reserve adds none.
            set -- ${'$'}(awk '${'$'}2 == "/overlay" { print ${'$'}1, ${'$'}3; exit }' /proc/mounts)
            echo ${'$'}1 ${'$'}2 ${'$'}(cat /sys/fs/ext4/${'$'}{1##*/}/reserved_clusters 2>/dev/null)
        """.trimIndent()

        /** The command line of each `logread -f` process, its arguments separated by spaces. */
        internal const val LOG_FOLLOWERS = "for c in /proc/[0-9]*/cmdline; do tr '\\000' ' ' < \$c; echo; done " +
            "2>/dev/null | grep -E '^[^ ]*logread .*-f'"

        /** GL's two settings of the Enhanced Kill Switch: `0`, and absent, while it is on. */
        const val DEFAULT_POLICY = "route_policy.@default[0].enabled"
        const val VPN_TO_MAIN = "network.vpn_to_main"
        private const val LOCK = "/var/lock/churn.lock"

        /** The free-space overwrite's own lock, which restore.sh takes too. */
        private const val OVERWRITE_LOCK = "/var/lock/churn-overwrite.lock"
        const val SYSUPGRADE = "/etc/sysupgrade.conf"

        /**
         * Churn's keep file. GL's firmware upgrades keep the paths that the files in its folder list, and
         * OpenWrt's `sysupgrade` those and the ones in [SYSUPGRADE] (development.md, "Files on the router").
         */
        const val KEEP_FILE = "/lib/upgrade/keep.d/churn"

        /**
         * What Churn's keep file holds. GL's upgrade joins the keep files with `cat`, so a file before Churn's whose
         * last line has no line break runs into the comment, not into a path.
         */
        const val KEEP_LIST = "# Churn: keeps its folder, its firewall rules and this file across firmware upgrades " +
            "that keep settings. See $CHURN/README.txt.\n$CHURN/\n$FIREWALL\n$KEEP_FILE\n"

        /** Deletes the lines that earlier versions of the app added to [SYSUPGRADE], if it has them. */
        internal val SYSUPGRADE_LINES_GONE = """
            if grep -qsxF -e $CHURN/ -e $FIREWALL $SYSUPGRADE; then
            	sed -i -e '/^\/etc\/churn\/$/d' -e '/^\/etc\/nftables\.d\/churn\.nft$/d' $SYSUPGRADE
            fi
        """.trimIndent()

        private const val ESIM_API = "http://127.0.0.1:3456/sdk/v1"

        /** GL's uci setting that names the flash file its system log is written to. */
        const val LOG_FILE = "system.@system[0].log_file"

        /** GL's uci value for the ICCID of the active card. */
        const val MODEM_ICCID = "network.modem_cpu.iccid"

        /** The file that GL's setting for its system log named on our Mudi 7. */
        private const val SYS_LOG = "/etc/sys_log"
        private const val CELLULAR = "/etc/config/cellular"

        /** GL's card files: its settings for each card, and the APN that worked for each. */
        const val SIM_MAP = "$CELLULAR/sim_map.json"
        const val APN_HISTORY = "$CELLULAR/history_apn_database.json"
        private const val ESIM = "/root/esim"

        /** The folder of the eSIM manager's records, a file per chip. */
        const val ESIM_RECORDS = "$ESIM/db"

        /** The file in which the eSIM manager keeps an IMEI of its own. */
        const val ESIM_IMEI = "$ESIM/imei"

        /**
         * The removal test's probe: a folder on the overlay's partition beside the zero files' folder, outside the
         * files the router sees, which the test deletes again.
         */
        const val PROBE = "/overlay/churn-probe"

        /**
         * Fills the overlay's free space with zeros, then frees 512 MB of it again. ext4 keeps back free space that
         * even root can't fill, 16 MB on the Mudi 7, and copies of deleted files would stay in it, so the fill sets
         * that reserve to 0 and puts it back at the end, or when the run is stopped; a reboot also puts it back. A
         * run doesn't start while the reserve reads 0, as after a run killed before it put the reserve back, since it
         * would then put back 0.
         *
         * A run holds [OVERWRITE_LOCK] from start to end. A run that the app's connection lost most likely goes on,
         * and the next one then waits for it, and finds the partition mostly filled, instead of deleting its fill
         * files. restore.sh takes the lock too before it deletes the zero files. Modem commands don't wait for it.
         *
         * 64 MB parts come first, each flushed to the flash before the next, so the partition is full only briefly. It
         * is 2.9 GB, so `dd` stops at a full partition after at most 47 parts. Files of 4 KB then take the single free
         * blocks between small files that the parts leave, where old versions of GL's config files are. Their
         * directories are made beforehand, once the reserve is 0, so that a partition full but for the reserve has room
         * for them, and with at most 300 names each, so that they never need a new block on the full partition.
         * Everything is flushed before the 4 KB files are deleted and the parts are kept, since the zeros of a file
         * deleted before they are written out never reach the flash. Fill files left by an earlier run that stopped
         * are deleted first.
         *
         * After the fill, a run prints the free space left, which should be none, and fails above 64 kB. From the
         * reserve on, a run that fails still deletes its fill files, puts the reserve back, frees the 512 MB and turns
         * the journal over, both below, and then exits with the status of its first failure: 2 without the lock, 3 for
         * a reserve that reads 0, 4 without the zero files' folder or its link, 5 for a reserve it can't set to 0, 6
         * for free space left after the fill, 7 for a reserve it can't set back and 8 for a journal it can't turn
         * over. A signal makes it exit with 1.
         *
         * The 64 MB parts stay, in `/overlay/churn-zeros` beside the router's own files, and the oldest are deleted
         * only until 512 MB are free, also when the run is stopped. Deleted data can then only be in those 512 MB, so
         * the next run fills about 0.5 GB instead of 2.9 GB. `/etc/churn/zeros` links to the folder, and restore.sh
         * deletes both.
         *
         * Last, a run turns ext4's journal over, which holds copies of the metadata blocks that recent changes wrote,
         * among them a directory's block with the names of files since deleted, such as an eSIM record named by its
         * chip's EID (#122). jbd2 starts writing the journal at its beginning again at every mount, so a boot that
         * writes little leaves the rest as earlier boots wrote it. In five rounds, a run makes as many folders in
         * `/overlay/churn-turnover` as the journal's largest transaction holds blocks, a quarter of the journal in the
         * Mudi 7's Linux 5.15 and a third in Linux 6.12, has ext4 commit them by flushing a file with `dd`'s
         * `conv=fsync`, and deletes them. Each new folder's block goes to the journal, so the rounds write over all of
         * it. The run then prints the folders a round took and the kB the turnover wrote, as ext4 counts them, which
         * the removal test leaves out of what the fill wrote (H15). On a disk image with the Mudi 7's 64 MB journal and
         * its transactions, the rounds wrote about 88 MB. If `dd` fails, a `sync` commits the folders instead, which
         * also writes their blocks to their own place on the flash and so about doubles that. A run deletes a
         * turnover's folder that a run which stopped left, as it does fill files.
         */
        internal val OVERWRITE_FREE_SPACE = """
            exec 8>$OVERWRITE_LOCK && flock 8 || exit 2
            dev=${'$'}(awk '${'$'}2 == "/overlay" { print ${'$'}1; exit }' /proc/mounts)
            ext4=/sys/fs/ext4/${'$'}{dev##*/}
            reserve=${'$'}ext4/reserved_clusters
            size=${'$'}(cat ${'$'}reserve)
            [ "${'$'}size" -gt 0 ] 2>/dev/null || { echo "ext4's reserve is ${'$'}{size:-unreadable}"; exit 3; }
            zeros=/overlay/churn-zeros
            turnover=/overlay/churn-turnover
            status=0
            fail() { [ "${'$'}status" -gt 0 ] || status=${'$'}1; }
            free_kb() { df -k /overlay | awk 'END { print ${'$'}(NF - 4) - ${'$'}(NF - 3) }'; }
            trim() {
            	for f in ${'$'}(ls ${'$'}zeros | sort -n); do
            		[ "${'$'}(free_kb)" -ge 524288 ] && break
            		rm ${'$'}zeros/${'$'}f
            		sync
            	done
            }
            turn_over() {
            	max=${'$'}(awk '/each up to/ { print ${'$'}(NF - 1) }' /proc/fs/jbd2/${'$'}{dev##*/}-8/info) || return
            	[ "${'$'}max" -gt 0 ] 2>/dev/null || return
            	kb=${'$'}(cat ${'$'}ext4/lifetime_write_kbytes) || return
            	r=0
            	while [ "${'$'}r" -lt 5 ]; do
            		mkdir ${'$'}turnover && (cd ${'$'}turnover &&
            			awk -v n=${'$'}max 'BEGIN { for (i = 0; i < n; i++) print i }' | xargs mkdir) || return
            		dd if=/dev/zero of=${'$'}turnover/z bs=4k count=1 conv=fsync 2>/dev/null || sync
            		rm -rf ${'$'}turnover
            		r=${'$'}((r + 1))
            	done
            	sync
            	kb=${'$'}((${'$'}(cat ${'$'}ext4/lifetime_write_kbytes) - kb))
            	echo "ext4's journal turned over with 5 rounds of ${'$'}max folders, writing ${'$'}kb kB"
            }
            rm -rf /overlay/churn-fill.* ${'$'}turnover
            ln -sfn ${'$'}zeros $CHURN/zeros && mkdir -p ${'$'}zeros || exit 4
            trap 'rm -rf /overlay/churn-fill.* ${'$'}turnover; sync; echo ${'$'}size > ${'$'}reserve; trim; exit 1' \
            	HUP INT TERM PIPE
            echo 0 > ${'$'}reserve || fail 5
            d=0
            while [ "${'$'}d" -lt 16 ]; do mkdir /overlay/churn-fill.d${'$'}d; d=${'$'}((d + 1)); done
            sync
            i=0
            while [ "${'$'}i" -lt 256 ] && dd if=/dev/zero of=/overlay/churn-fill.${'$'}i bs=1M count=64 2>/dev/null; do
            	sync
            	i=${'$'}((i + 1))
            done
            d=0
            while [ "${'$'}d" -lt 16 ]; do
            	f=/overlay/churn-fill.d${'$'}d
            	i=0
            	while [ "${'$'}i" -lt 300 ] && dd if=/dev/zero of=${'$'}f/${'$'}i bs=4k count=1 2>/dev/null; do
            		i=${'$'}((i + 1))
            	done
            	[ "${'$'}i" -lt 300 ] && break
            	d=${'$'}((d + 1))
            done
            sync
            left=${'$'}(free_kb)
            echo "${'$'}left kB free after the fill"
            [ "${'$'}left" -le 64 ] || fail 6
            rm -rf /overlay/churn-fill.d*
            n=${'$'}(ls ${'$'}zeros | sort -n | tail -n 1)
            for f in /overlay/churn-fill.*; do
            	n=${'$'}((${'$'}{n:-0} + 1))
            	mv ${'$'}f ${'$'}zeros/${'$'}n
            done
            sync
            echo ${'$'}size > ${'$'}reserve || fail 7
            trim
            turn_over || { echo "ext4's journal wasn't turned over"; fail 8; }
            rm -rf ${'$'}turnover
            sync
            exit ${'$'}status
        """.trimIndent()

        /** The overwrite's line on its turnover of ext4's journal, with the kB that the turnover wrote. */
        private val TURNOVER_WRITTEN =
            Regex("""^ext4's journal turned over with .*, writing (\d+) kB$""", RegexOption.MULTILINE)

        /**
         * Churn's firewall rules, for GL's main DNS server running as user [dnsmasqUid]. development.md, "Churn's
         * firewall rules", explains them.
         */
        fun firewallRules(dnsmasqUid: Int) = """
            # Churn's firewall rules: https://github.com/churn-id/churn-id
            # The Churn app writes this file, and /etc/churn/restore.sh removes it.
            # GL's firewall, fw4, loads it into its table inet fw4.

            # Over the SIM, only the router's WireGuard packets go out, which
            # carry the mark 0x8000. Postrouting sees the interface a packet
            # really leaves on, also after churn_route has re-routed it.
            chain churn_sim {
            	type filter hook postrouting priority 0; policy accept;
            	oifname "rmnet_data*" fib saddr type local meta mark 0x8000 meta l4proto udp counter accept
            	oifname "rmnet_data*" counter drop
            }

            # What the router itself starts toward the SIM gets GL's tunnel
            # mark, so it goes through the tunnel, or nowhere while it is down.
            chain churn_route {
            	type route hook output priority mangle; policy accept;
            	oifname "rmnet_data*" ct direction original meta mark & 0x0000f000 == 0x00000000 counter meta mark set meta mark & 0xffff1fff | 0x00001000
            }

            # GL's main DNS server asks the VPN's DNS server, through GL's DNS
            # server for the tunnel on port 2153.
            chain churn_dns {
            	type nat hook output priority -100; policy accept;
            	meta skuid $dnsmasqUid meta mark & 0x0000f000 == 0x00001000 meta l4proto { tcp, udp } th dport 53 counter redirect to :2153
            }
        """.trimIndent() + "\n"

        /** [s] as one single-quoted shell word. */
        fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

        /** Runs [command] while holding Churn's lock, which keeps Churn's own modem operations apart. */
        private fun locked(command: String) = "exec 9>$LOCK && flock 9 && $command"
    }
}
