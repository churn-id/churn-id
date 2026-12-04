package id.churn

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Mudi 7 as development.md describes it, answering the commands [Router] sends. It notes every change made
 * while the radio was on, and every modem command sent without Churn's lock.
 */
class FakeRouter : Shell {

    class Card(val iccid: String, val imsi: String, val pinLocked: Boolean = false)

    /** GL's firmware version, the OpenWrt release it is built on, and the modem's firmware revision. */
    var glVersion = "4.10.0"
    var openwrtRelease = "23.05.4"
    var modemRevision = "RG650VEU00ADR02A04G8G"

    /** For the modem repeating each AT command before its answer, as for a while after power-on (verified). */
    var modemEchoes = false

    /** Commands the firmware doesn't have. Our Mudi 7 has every one Churn runs. */
    val absentCommands = mutableSetOf<String>()

    /**
     * Answers to AT commands that replace the modem's own, such as another modem firmware might give, each without its
     * final `OK`. Only the router checks' tests use them.
     */
    val atAnswers = mutableMapOf<String, String>()

    /** uci settings that replace the router's own, or remove them for null, such as another GL firmware might hold. */
    val uciAnswers = mutableMapOf<String, String?>()

    /** What `uci get` answers for a setting that isn't there, as on our Mudi 7 (U11). */
    var uciNotFound = "uci: Entry not found"

    /** uci configs that don't load, as after a power loss during a commit, which `uci get` answers with an error. */
    val brokenConfigs = mutableSetOf<String>()

    /**
     * Answers to commands that replace the router's own, such as another GL firmware might give, also where another
     * tool on the router narrows a command's answer before it comes back, as `jsonfilter` does for `ifstatus`.
     */
    val answers = mutableMapOf<String, String>()

    /** Commands that fail, such as on a firmware without what they read, also where another tool narrows the answer. */
    val failing = mutableSetOf<String>()

    /** Milliseconds, advanced by the tests' sleep. */
    var clock = 0L

    /** The router's clock, in seconds since 1970, which [clock] advances. */
    val time get() = START_TIME + clock / 1000
    private var bootedAt = -600_000L
    val uptime get() = (clock - bootedAt) / 1000.0

    /** The ID Linux gives the current run, a new one at every power-on, in Linux's format. */
    var bootId = UUID.randomUUID().toString()

    /** GL's airplane mode as committed, which a power-on starts with. */
    var airplaneMode = false

    /**
     * How long GL's cellular manager takes to follow airplane mode set with the commit, in milliseconds, as on our
     * router, where the radio was still on a second after it. Only the leak watch's tests set it.
     */
    var airplaneModeMillis = 0L

    /** When airplane mode was last committed, by [clock], and as GL's cellular manager had it before. */
    private var committedAt = 0L
    private var inUseBeforeCommit = false

    /** Airplane mode as GL's cellular manager has it. */
    private val airplaneModeInUse
        get() = if (clock - committedAt < airplaneModeMillis) inUseBeforeCommit else airplaneMode

    /** Turns airplane mode off as the user does on GL's screen, which writes and commits the setting at once (U10). */
    fun turnAirplaneModeOffOnScreen() {
        inUseBeforeCommit = airplaneModeInUse
        committedAt = clock
        airplaneMode = false
        countTraffic()
    }

    /** For the radio that never turns off. */
    var radioStuckOn = false

    /** For a `/proc/uptime` that doesn't parse. */
    var uptimeBroken = false

    /** For a modem that refuses IMEI writes. */
    var imeiWritesRefused = false

    /** For a modem that answers IMEI writes with OK and keeps its pair, as only a broken one would. */
    var imeiWritesIgnored = false

    /** For a modem that takes IMEI 1 and refuses IMEI 2, as only a broken one would: a pair written halfway. */
    var imei2WriteRefused = false

    /**
     * For an `AT+QPRTPARA=1` that doesn't save the written IMEIs, against M7 in router-tests.md. Only the power cycle
     * test's tests use it.
     */
    var imeiSaveIgnored = false
    var imei1 = "356090215000002"
    var imei2 = "356090215000077"

    /** The IMEIs as last saved to flash, while a later write isn't saved yet. Power-on brings them back. */
    private var savedImeis: ImeiPair? = null
    var slot2 = Slot2.SIM2
    var activeSlot = 2

    /** GL's uci setting naming the flash file its system log goes to; null once the app turns the log off. */
    var logFile: String? = "/etc/sys_log"

    /** For a log service that doesn't start the `logread` that writes [logFile]. */
    var logreadMissing = false

    /** For a `logread` that goes on writing `/etc/sys_log` once the setting is deleted and the log service reloaded. */
    var logreadStuck = false

    /**
     * For a `logread` that runs but doesn't open the file [logFile] names, against H3. Only the removal test's tests
     * use it.
     */
    var logreadOpensNoFile = false

    /** The ICCID GL recorded for the active card (`network.modem_cpu.iccid`), as GL stores it, or null for none. */
    var modemCpuIccid: String? = "8941000000000000015F"

    /** Set once the app overwrites the overlay's free space. */
    var freeSpaceOverwritten = false

    /**
     * For an overwrite that leaves ext4's reserve at 0, against H13 in router-tests.md. Only the removal test's tests
     * use it.
     */
    var overwriteLeavesReserveOff = false

    /**
     * For a GL that saves `sim_map.json` while the overwrite has filled the partition and leaves it cut short, against
     * H14. Only the removal test's tests use it.
     */
    var overwriteCutsSimMap = false

    /**
     * The mode, owner and group of GL's card files, as `ls -ln` shows them, where they aren't those of a new file of
     * root's, `-rw-r--r-- 0 0`. We haven't recorded GL's own.
     */
    val cardFileModes = mutableMapOf<String, String>()

    /**
     * For a `cp -p` that doesn't keep a file's mode, owner and group, against H20 in router-tests.md. Only the removal
     * test's tests use it.
     */
    var copyDropsModes = false

    /**
     * What files held before they were deleted or replaced, which stays on the overlay's raw partition until the
     * free-space overwrite fills the free space.
     */
    val freeSpace = mutableListOf<ByteArray>()

    /** The numbers of each of the app's counts on the raw partition, which it sends as input. */
    val numbersCounted = mutableListOf<List<String>>()

    /**
     * For a read of the raw partition that fails without an error and finds no number, against H10 and H11, and
     * against the check of the removal test's probe. Only the removal test's tests use it.
     */
    var rawReadFindsNothing = false

    /**
     * What ext4's metadata, its journal and its inode tables, still holds of names and of small files since deleted
     * or written anew, where the overwrite doesn't reach. Only a file system broken against H22 or H23 holds any.
     */
    private val metadata = mutableListOf<ByteArray>()

    /**
     * For a journal that, once the overwrite is done, still holds a copy of a directory's block from before a file in
     * it was deleted, as ours did before the overwrite turned it over (#122), against H22. Only the removal test's
     * tests use it.
     */
    var journalKeepsNames = false

    /**
     * For an ext4 with `inline_data`, which keeps a small file's data in its inode, where it stays once the file is
     * written anew, against H23. Only the removal test's tests use it.
     */
    var inlineData = false

    /**
     * GL's system log in RAM since the router started, which `logread` writes to the file [logFile] names when the log
     * service starts it: lines naming the card in the tray and an earlier card, by ICCID and IMSI, and the modem's
     * IMEIs.
     */
    var logBuffer = "user.info Diag_Lib[1]: iccid[8941000000000000015F] imsi[228010000000001]\n" +
        "user.info Diag_Lib[1]: iccid[8941000000000000023F] imsi[228010000000002]\n" +
        "user.info gl_modem[1]: imei[356090215000002] imei2[356090215000077]\n"

    /** The kB written to the overlay's partition since its file system was made, as ext4 counts them. */
    var lifetimeWrittenKb = 41_943_040L

    /** How fast the overwrite writes to the flash, in kB/s: on our Mudi 7, 2.9 GB took about 3 minutes. */
    var flashWriteKbPerSecond = 16_000L

    /** The free space the overwrite leaves, in kB: 512 MB, but for an overwrite broken against H15. */
    var overwriteKeepsFreeKb = 524_288L

    /**
     * What the overwrite's turnover of ext4's journal writes, in kB, which it prints: as much as on a disk image with
     * our Mudi 7's 64 MB journal and its transactions (development.md, "Clearing the SIM history").
     */
    var journalTurnoverKb = 90_244L

    /** For an overwrite that leaves fill files, against H15. Only the removal test's tests use it. */
    var overwriteLeavesFillFiles = false

    /**
     * For an overwrite whose fill leaves 1 MB free, against H21, which it reports once it has kept its parts and freed
     * the 512 MB. Only the swap's and the removal test's tests use it.
     */
    var overwriteFillFallsShort = false

    /** The overlay's device and file system, or null for none, and the blocks that ext4 keeps back from it. */
    var overlayDevice = "/dev/mmcblk0p59"
    var overlayType: String? = "ext4"
    var reservedClusters = 4096L

    /** The files in `/etc` written in the last 2 minutes, as our Mudi 7 listed them with the SIM online. */
    var etcWritten = listOf(
        "/etc/config/cellular/slot_map.json",
        "/etc/gl_modem_traffic/cpu/total_5g",
        "/etc/gl_modem_traffic/cpu/total_sim2",
    )

    /** The flash's `life_time` and `pre_eol_info`, as our Mudi 7 showed them. */
    var flashLifeTime = "0x01 0x01"
    var flashPreEol = "0x01"

    /** The enabled profile's ICCID as `AT+ICCID` gives it, or null for none. */
    var esimProfile: String? = "8944000000000000123F"

    /** How long the chip doesn't answer after a disable, while the modem reloads it; GL's eSIM manager waits 5 s. */
    var esimReloadMillis = 5_000L
    private var esimReloadsUntil = 0L

    /** For GL's eSIM manager leaving the profile enabled at this many requests, as it did once at our step 1. */
    var esimRequestsIgnored = 0

    /**
     * For GL's cellular manager refusing this many switches of slot 2 with [switchError], without switching, as it
     * refused one with "lock failed".
     */
    var slot2SwitchesRefused = 0

    /** The same for switches of the active slot. */
    var activeSlotSwitchesRefused = 0
    var switchError = "lock failed"

    /** The [clock] at each slot switch that the app asked for. */
    val switchTimes = mutableListOf<Long>()
    var trayCard: Card? = Card("8941000000000000015F", "228010000000001")

    /**
     * For a modem that lets the built-in eSIM answer in slot 2 with slot 2 on the SIM 2 tray, against E4 in
     * router-tests.md. Only the dry run's test uses it.
     */
    var esimAnswersOnTray = false

    /**
     * For a shell that stops reading restore.sh, without an error, once the script deleted Churn's folder and itself,
     * against F12 in router-tests.md. Only the removal test's test uses it.
     */
    var restoreEndsEarly = false

    /** For a restore.sh that leaves the IMEIs as they are, against F7. Only the removal test's tests use it. */
    var restoreKeepsImeis = false

    /** For a restore.sh that leaves GL's system log off, against F9. Only the removal test's tests use it. */
    var restoreKeepsLogOff = false

    /** For a restore.sh that leaves the zero files, against F10. Only the removal test's tests use it. */
    var restoreKeepsZeroFiles = false

    /** For a restore.sh that leaves the fill files, against F10. Only the removal test's tests use it. */
    var restoreKeepsFillFiles = false

    /**
     * For a restore.sh that leaves GL's connection check off for the SIM, against F15. Only the removal test's tests
     * use it.
     */
    var restoreKeepsConnectionCheckOff = false

    /**
     * For zero files that something holds open as restore.sh deletes them, so that their space doesn't come free,
     * against F10. Only a broken firmware gets here, and only the removal test's tests use it.
     */
    var zeroFilesHeldOpen = false

    /**
     * For a restore.sh that deletes Churn's firewall rules but leaves their chains, as a reload of GL's firewall does,
     * against F11. Only the removal test's tests use it.
     */
    var restoreKeepsChains = false

    /** For a restore.sh that leaves Churn's firewall rules' file, against F11. Only the removal test's tests use it. */
    var restoreKeepsFirewallFile = false

    /** For a restore.sh that leaves Churn's folder, against F8 and F12. Only the removal test's tests use it. */
    var restoreKeepsFolder = false

    /** For a restore.sh that leaves Churn's keep file, against F12. Only the removal test's tests use it. */
    var restoreKeepsKeepFile = false

    /**
     * For a restore.sh that leaves the eSIM manager's own IMEI as it was, against F16. Only the removal test's tests use
     * it.
     */
    var restoreKeepsEsimImei = false

    /**
     * For an eSIM manager that writes the IMEI it read at its start back over the one the app wrote, against H25. Only
     * the removal test's tests use it.
     */
    var esimManagerKeepsImei = false

    /** The card in the SIM 1 tray, which Churn never uses. */
    var tray1Card: Card? = null
    var scheduledReboot = false

    /** Which of GL's Wi-Fi networks are on in its settings, such as `wifi2g`. All are off, as rule 4 asks. */
    var wifiNetworksOn = emptySet<String>()

    /** Which of GL's radios are off in its settings, such as `wifi0`. All are on, as on our Mudi 7. */
    var wifiRadiosOff = emptySet<String>()

    /** Whether the wireless interface `wlan0` is up, as while a network on its radio is on. */
    var wlanUp = false

    /** GL's Enhanced Kill Switch in GL's settings, and in the routing rules in use, which follow at a reload. */
    var killSwitchSet = true
    var killSwitchInUse = true

    /** For a network reload that leaves the routing rules as they are. */
    var reloadIgnored = false

    /** For a radio that comes on at a reload of the network, the firewall or the log service. */
    var radioOnAtReload = false

    /** The network interface the VPN tunnel in GL's route policy uses, or null for no tunnel. */
    var vpnTunnel: String? = "wgclient1"

    /** The tunnel's type in GL's route policy. */
    var vpnType = "wireguard"

    /** Whether the tunnel's interface is up, as while GL's VPN client has the tunnel connected. */
    var tunnelUp = true

    /** Whether the tunnel is switched on in GL's VPN dashboard. */
    var tunnelOn = true

    /** The mark the tunnel's WireGuard interface sends with, as `wg show` gives it. */
    var wireguardMark = "0x8000"

    /** The network device GL's cellular interface uses while it is up. */
    var simDevice = "rmnet_data0"

    /**
     * GL's `kmwan.modem_cpu.disabled`, which turns its connection check off for the SIM with `1`: `0` on our Mudi 7
     * before Churn, or null for none.
     */
    var kmwanSimDisabled: String? = "0"

    /** For a GL without the connection check's member for the SIM in its settings, `kmwan.modem_cpu`. */
    var kmwanSimMissing = false

    /**
     * Whether GL's kmwan module holds its member for the SIM, and so pings the member's tracks over the SIM while it is
     * online, past netfilter's postrouting hook (verified). The module takes the member up when the SIM's interface
     * comes up with the member enabled, and keeps it until kmwan restarts or the router powers off (inferred: the
     * worst case for Churn).
     */
    var kmwanHoldsSim = false

    /** For a restart of kmwan that leaves the module's members as they are. */
    var kmwanRestartIgnored = false

    /** When the module began pinging over the SIM, by [clock], while it does, and the pings counted since. */
    private var kmwanPingingSince: Long? = null
    private var kmwanPings = 0L

    /** The bridge the USB-C port's network device `ecm0` is in, or null for none. */
    var usbBridge: String? = "br-lan"
    var poweredOff = false

    /**
     * For a `poweroff` that doesn't shut the router down, against B4 in router-tests.md. Only the power cycle test's
     * tests use it.
     */
    var poweroffIgnored = false
    /** The router's files, with the eSIM manager's own IMEI as it wrote it: IMEI 1 of an earlier card. */
    val files = mutableMapOf(ESIM_IMEI to EARLIER_IMEI1.toByteArray())

    /** The modes that the app gave [files], as chmod takes them, such as 600. */
    val modes = mutableMapOf<String, String>()

    /** Churn's folder's mode, as `ls` shows it, and the user ID that owns the folder and its files. */
    var churnFolderMode = "drwx------"
    var churnOwner = 0

    /** Where `/etc/churn/zeros` links to, once the free-space overwrite made the link. */
    var zerosLink: String? = null

    /** The kB that Churn's zero files take, once the free-space overwrite made them; the overlay's free space less. */
    var zeroFilesKb = 0L

    /** The kB of the fill files in /overlay that a clearing that stopped left. */
    var fillFilesKb = 0L

    /** The kB of deleted files that something still holds open, so that their space isn't free yet. */
    private var heldKb = 0L

    /** The kB that GL's files took on the overlay since the fake started. */
    private var writtenKb = 0L

    /** The overlay's free space, in kB. */
    private val overlayFreeKb get() = OVERLAY_FREE_KB - zeroFilesKb - fillFilesKb - heldKb - writtenKb

    /** What `du` counts in Churn's folder, in kB, and whether `sysupgrade -l` follows the link to the zero files. */
    var churnFolderKb = 12L
    var upgradeFollowsLinks = false

    /** /etc/sysupgrade.conf, with GL's lines and any that earlier versions of the app added. */
    var sysupgrade = "/etc/config/\n/etc/profile"

    /** The user ID of GL's main DNS server, 453 on our Mudi 7. */
    var dnsmasqUid = 453

    /**
     * What listens on UDP ports 53 and 2153 as [Router.dnsServers] reads it: port, program, user ID and the file the
     * program takes its servers from, as on our Mudi 7 with a WireGuard tunnel.
     */
    val dnsServers = mutableListOf(
        "2153|dnsmasq|456|/tmp/resolv.conf.d/resolv.conf.wgclient1",
        "53|dnsmasq|453|/tmp/resolv.conf.d/resolv.conf.auto",
    )

    /**
     * The lines of GL's firewall rules that hold `redirect to :2153` or `lan_drop_leaked_dns`, as our Mudi 7 listed
     * them with a WireGuard tunnel, without their indent: the redirect of devices' lookups marked for the tunnel, the
     * drop of those sent past the router, and GL's redirects for its own processes.
     */
    val glDnsRules = mutableListOf(
        "udp dport 53 meta mark & 0x0000f000 != 0x00008000 counter packets 0 bytes 0 drop " +
            "comment \"!fw4: lan_drop_leaked_dns\"",
        "meta l4proto udp meta mark & 0x0000f000 == 0x00001000 fib daddr type local redirect to :2153",
        "tcp dport 53 meta mark & 0x0000f000 == 0x00001000 meta skuid 453 redirect to :2153",
        "udp dport 53 meta mark & 0x0000f000 == 0x00001000 meta skgid 10000 redirect to :2153",
    )

    /** For a firewall that can't load Churn's rules, such as a later fw4 or nftables that rejects one of them. */
    var fw4Rejects = false

    /** The chains of Churn's firewall rules that fw4 loaded at its last reload. */
    val loadedChains = mutableSetOf<String>()

    /**
     * The leak watch's counters in the router's firewall, while the app has them there: of the packets that tried to
     * leave over the SIM, and of those that got past Churn's rules, by IP version. A reload of GL's firewall keeps them
     * (inferred), and a power-off deletes them.
     */
    class LeakCounters {
        var tried = Count(0, 0)
        var passed4 = Count(0, 0)
        var passed6 = Count(0, 0)
    }
    var leakCounters: LeakCounters? = null

    /**
     * WireGuard's messages per second over the SIM, once the router is online and the first one, the handshake, has
     * gone, and the bytes of each without the IP and UDP headers, as WireGuard counts them: our guesses for a tunnel
     * that carries little.
     */
    var wireguardPerSecond = 5
    var wireguardMessageBytes = 100L

    /** How long after the router goes online WireGuard sends its first message, the handshake. */
    var handshakeMillis = 3_000L

    /**
     * The router's own packets that Churn's rules drop as it goes online, of a kind we haven't seen: 4 in each leak
     * watch on our router. GL's connection check's pings aren't among them: they leave past the rules.
     */
    var droppedGoingOnline = 4L

    /**
     * For packets that leave over the SIM past the firewall as the router goes online, against D11 in router-tests.md.
     * Only the leak watch's tests use it.
     */
    var unseenGoingOnline = 0L

    /** For a router that splits each of WireGuard's packets into two fragments on the SIM. */
    var fragmentsWireguard = false

    /** For a tunnel to a VPN server's IPv6 address. */
    var tunnelOverIpv6 = false

    /** For a SIM interface that is made anew as the router goes online, which restarts its count. */
    var remakesInterface = false

    /**
     * For packets with WireGuard's mark that aren't WireGuard's, sent as the router goes online, which get past Churn's
     * rules, against D9 in router-tests.md. Only the leak watch's tests use it.
     */
    var markedGoingOnline = 0L

    /** For WireGuard's packets without the mark, which Churn's rules drop, against D9. */
    var wireguardUnmarked = false

    /** How long after the router goes online GL's VPN client makes the tunnel's interface anew, if it does. */
    var tunnelRemadeAfter: Long? = null

    /** For WireGuard sending a packet while each read of the SIM's traffic is under way. */
    var wireguardWhileRead = false

    /** For an uplink over the Ethernet port besides the SIM. */
    var wiredUplink = false

    /** For a main routing table that keeps the SIM's default route in airplane mode. */
    var keepsSimRoute = false

    /**
     * How long after the router goes online chrony first updates the clock from one of its servers, which it reaches
     * through the tunnel once WireGuard's handshake has come, or null for never.
     */
    var clockSyncMillis: Long? = 20_000L

    /** For chrony taking its own clock as its reference, as with its setting `local`, and reaching no server. */
    var chronyLocal = false

    /** When WireGuard last completed a handshake, in seconds since 1970, or 0 for never. */
    var latestHandshake = 0L

    /** When chrony last updated the clock from one of its servers, in seconds since 1970, or null for never. */
    private var clockUpdated: Long? = null

    /**
     * When the router last went online, by [clock], or null while it is offline. The SIM's traffic is counted up to
     * [trafficAt].
     */
    private var onlineAt: Long? = null
    private var trafficAt = 0L

    /** The packets each of the SIM's data interfaces sent, and its index, by its name. */
    private val simSent = SIM_INTERFACES.associateWith { 0L }.toMutableMap()
    private val simIndexes = SIM_INTERFACES.withIndex().associate { (i, name) -> name to 30 + i }.toMutableMap()

    /** The fragments the router made of IPv4 packets since it started, as `/proc/net/snmp` counts them. */
    var fragmentsMade = 0L

    /** The bytes that WireGuard sent to the tunnel's peer, without their IP and UDP headers, and the tunnel's index. */
    private var wireguardBytes = 0L
    private var tunnelIndex = 40

    /** The reads of the SIM's traffic while the router was online. */
    private var readsWhileOnline = 0

    val commands = mutableListOf<String>()
    val changes = mutableListOf<String>()
    val unsafe = mutableListOf<String>()
    val unlocked = mutableListOf<String>()

    /** The radio state the modem reports. For some seconds after power-on it is on, whatever the settings. */
    val radio
        get() = when {
            radioStuckOn || uptime < radioWindowEnd || radioBurst?.contains(uptime) == true -> 1
            airplaneModeInUse -> 4
            else -> 1
        }

    /** The end of the radio-on window after power-on, in seconds of uptime: the latest we measured, as B2 says. */
    var radioWindowEnd = 58.0

    /**
     * For a radio that comes on again after the window, while the router starts, against B3 in router-tests.md. Only
     * the power cycle test's tests use it.
     */
    var radioBurst: ClosedFloatingPointRange<Double>? = null

    /** When the modem first answers after power-on, in seconds of uptime, for [modemAnswers]. */
    var modemAnswersFrom = 30.0

    /**
     * The modem doesn't answer for a while after power-on (development.md, "After power-on"); 30 s is our guess, not
     * a measurement. The swap sends no modem command before 120 s, so only a swap that sends one too early gets here,
     * or the power cycle test, which watches the modem from the moment it reaches the router.
     */
    private val modemAnswers get() = uptime >= modemAnswersFrom

    /**
     * GL's records of [cards], given by their ICCIDs as GL stores them, in the files and formats of our Mudi 7: the
     * system log, the two card files, and a record in the eSIM manager's folder for each, as if each card were an
     * eSIM adapter card. The eSIM manager's log names them too.
     */
    fun recordCards(vararg cards: String) {
        val simMap = JSONObject()
        val apns = JSONArray()
        cards.forEachIndexed { i, iccid ->
            simMap.put(iccid, JSONObject().put("manual", false).put("pincode", "").put("roaming", true).put("cid", 1))
            apns.put(JSONObject().put("iccid", iccid).put("apn", "internet").put("ip_type", "IPV4V6").put("cid", 1))
            val record = JSONObject().put("iccid", iccid).put("ac_code", "").put("apn", "").put("oplmn", "")
            files["$ESIM_DB/${"${i + 1}".repeat(32)}"] =
                JSONObject().put("records", JSONObject().put(iccid, record)).toString().toByteArray()
        }
        files[SIM_MAP] = simMap.toString(2).toByteArray()
        files[APN_HISTORY] = JSONObject().put("apns", apns).toString(2).toByteArray()
        files[ESIM_LOG] = cards.joinToString("") { "get profile list: $it\n" }.toByteArray()
        files["/etc/sys_log"] = cards.joinToString("") { "user.info Diag_Lib[1]: iccid[$it]\n" }.toByteArray()
    }

    /** The time zone of the times in GL's eSIM manager's log: UTC (inferred). */
    var esimLogZone: ZoneOffset = ZoneOffset.UTC

    /** When GL's eSIM manager last wrote its log, by [time]. */
    private var esimLogWritten = 0L

    /** Adds [text] to GL's eSIM manager's log, after the time in [esimLogZone], as the eSIM manager writes it. */
    fun esimLogs(text: String) {
        val stamp = ESIM_TIME.format(Instant.ofEpochSecond(time).atOffset(esimLogZone))
        files[ESIM_LOG] = (files[ESIM_LOG] ?: ByteArray(0)) + "$stamp $text\r\n".toByteArray()
        esimLogWritten = time
    }

    /** The cards GL's `sim_map.json` still names. */
    val cardsInSimMap: Set<String>
        get() = JSONObject(files[SIM_MAP]!!.toString(Charsets.UTF_8)).keys().asSequence().toSet()

    /** The cards GL's `history_apn_database.json` still names. */
    val cardsInApnHistory: Set<String>
        get() {
            val apns = JSONObject(files[APN_HISTORY]!!.toString(Charsets.UTF_8)).getJSONArray("apns")
            return (0 until apns.length()).map { apns.getJSONObject(it).getString("iccid") }.toSet()
        }

    /** The cards the eSIM manager's records still name. */
    val cardsInEsimRecords: Set<String>
        get() = files.filterKeys { it.startsWith("$ESIM_DB/") }.values
            .flatMap { JSONObject(it.toString(Charsets.UTF_8)).getJSONObject("records").keys().asSequence() }.toSet()

    /**
     * For a power-on that leaves the routing rules without the Enhanced Kill Switch's, against K10 in router-tests.md.
     * Only the power cycle test's tests use it.
     */
    var bootDropsKillSwitchRules = false

    /**
     * For a power-on whose firewall doesn't load Churn's rules, against D14 in router-tests.md. Only the power cycle
     * test's tests use it.
     */
    var bootSkipsChurnRules = false

    /**
     * The cards that each power-on registered, by their ICCID as the tray card has it, with the IMEIs the modem had
     * then: the card in the SIM 2 tray while slot 2 is set to it, whatever airplane mode says (design.md, section 6).
     */
    val registrations = mutableListOf<Pair<String, ImeiPair>>()

    /** Power-on with the settings kept. */
    fun boot() {
        savedImeis?.let {
            imei1 = it.imei1
            imei2 = it.imei2
        }
        savedImeis = null
        trayCard?.takeIf { slot2 == Slot2.SIM2 }?.let { registrations += it.iccid to ImeiPair(imei1, imei2) }
        bootedAt = clock
        bootId = UUID.randomUUID().toString()
        poweredOff = false
        // The network and the firewall start from GL's settings and Churn's rules file.
        killSwitchInUse = killSwitchSet && !bootDropsKillSwitchRules
        loadedChains.clear()
        if (!bootSkipsChurnRules) loadChurnChains()
        // kmwan takes up no member at boot (/etc/init.d/kmwan), only once an interface comes up.
        kmwanHoldsSim = false
        kmwanPingingSince = null
        // A power-off deletes the leak watch's table, and the SIM's interfaces count anew.
        leakCounters = null
        onlineAt = null
        simSent.replaceAll { _, _ -> 0 }
        fragmentsMade = 0
    }

    override fun run(command: String, input: ByteArray?, timeoutSeconds: Long): Output {
        check(!poweredOff) { "The router is off" }
        countTraffic()
        commands += command
        val body = command.removePrefix(LOCK)
        if (body == command && MODEM.any { it in command }) unlocked += command
        return respond(body, input)
    }

    /** The answer to [command], or the one the tests give in its place. */
    private fun respond(command: String, input: ByteArray? = null): Output {
        answers[command]?.let { return ok(it) }
        if (command in failing) return Output(1, ByteArray(0), "")
        return answer(command, input)
    }

    private fun answer(command: String, input: ByteArray?): Output {
        Regex("""gl_modem -B cpu AT '(.*)' </dev/null""").matchEntire(command)?.let {
            val answer = at(it.groupValues[1])
            return if (modemEchoes && answer.status == 0) ok(it.groupValues[1] + "\r\r\n" + answer.text) else answer
        }
        Regex("""ubus -t 35 call modem.CPU.AT get_result_AT '(.*)'""").matchEntire(command)?.let {
            val request = JSONObject(it.groupValues[1])
            return cardAt(request.getInt("sub_id"), request.getString("cmd"))
        }
        Regex("""curl .* -d '(.*)' http://127.0.0.1:3456/sdk/v1""").matchEntire(command)?.let {
            return disable(JSONObject(it.groupValues[1]))
        }
        if (command == "ubus -t 30 call cellular.modem get_feature_config '{}'") return ok(FEATURE_CONFIG)
        Regex("""ubus -t 30 call cellular.modem set_feature_config '(.*)'""").matchEntire(command)?.let {
            return setFeatureConfig(JSONObject(it.groupValues[1]))
        }
        Regex("""uci get '(.*)'""").matchEntire(command)?.let { return uciGet(it.groupValues[1]) }
        val airplaneModeSet = Regex("""uci set 'glconfig.general.airplane_mode=([01])' && uci commit 'glconfig'""")
        airplaneModeSet.matchEntire(command)?.let {
            inUseBeforeCommit = airplaneModeInUse
            committedAt = clock
            airplaneMode = it.groupValues[1] == "1"
            countTraffic()
            return ok("")
        }
        if (command == "ip rule show") return ok(ipRules())
        // As our Mudi 7 listed them, with other addresses on the cellular network.
        if (command == "ip route show table 16800") return Output(2, ByteArray(0), "Dump terminated\n")
        if (command == "ip route show table main") return ok(mainRoutes())
        ROUTE_COUNT.matchEntire(command)?.let {
            val routes = respond("ip route show table ${it.groupValues[1]}")
            return Output(0, "${routes.text.count { c -> c == '\n' }}\n".toByteArray(), routes.stderr)
        }
        if (command == DEFAULT_ROUTE_DEVICES) {
            val routes = respond("ip route show table main")
            val devices = routes.text.lines().map(::fields).filter { it.firstOrNull() == "default" }
                .map { fields -> fields.zipWithNext().lastOrNull { it.first == "dev" }?.second ?: "-" }
            return Output(0, devices.joinToString("") { "$it\n" }.toByteArray(), routes.stderr)
        }
        WIFI_SETTINGS.matchEntire(command)?.let {
            val kept = Regex(it.groupValues[1])
            return ok(wirelessSettings().lines().filter(kept::matches).joinToString("") { line -> "$line\n" })
        }
        if (command == Router.WIRELESS_INTERFACES) return ok("wlan0 ${if (wlanUp) "up" else "down"}\n")
        if (command == "wg show all fwmark") {
            return ok(vpnTunnel?.takeIf { tunnelUp }?.let { "$it\t$wireguardMark\n" } ?: "")
        }
        if (command == "ls /sys/class/net") {
            return ok((NETWORK_DEVICES + listOfNotNull(vpnTunnel?.takeIf { tunnelUp })).joinToString("") { "$it\n" })
        }
        Regex("""ifstatus (\w+)""").matchEntire(command)?.let { return interfaceStatus(it.groupValues[1]) }
        INTERFACE_STATUS.matchEntire(command)?.let {
            val status = respond("ifstatus ${it.groupValues[1]}")
            if (status.status != 0) return Output(3, ByteArray(0), status.stderr)
            // As jsonfilter prints them: a string as it is, anything else as JSON. A missing field gives 1.
            val json = JSONObject(status.text)
            val values = listOf("up", "l3_device").mapNotNull { field -> json.opt(field)?.toString() }
            return Output(if (values.size < 2) 1 else 0, values.joinToString("") { "$it\n" }.toByteArray(), "")
        }
        // As our Mudi 7 showed it without -o, with another hardware address, on one line as -o puts it (inferred).
        if (command == "ip -o link show ecm0") {
            val master = usbBridge?.let { " master $it" } ?: ""
            return ok(
                "26: ecm0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500 qdisc pfifo_fast$master state UP mode DEFAULT " +
                    "group default qlen 1000\\    link/ether $USB_MAC brd ff:ff:ff:ff:ff:ff\n",
            )
        }
        if (command == USB_BRIDGE) {
            val link = respond("ip -o link show ecm0")
            if (link.status != 0) return Output(3, ByteArray(0), link.stderr)
            val bridges = fields(link.text).zipWithNext().filter { it.first == "master" }.map { it.second }
            return ok(bridges.joinToString("") { "$it\n" })
        }
        if (command == "uci -q show route_policy") return ok(routePolicy())
        if (command == "uci -q show chrony") return ok(CHRONY)
        if (command == "uci -q show firewall.block_lpa_port") return ok(LPA_RULE)
        if (command == "netstat -lnt") return ok(TCP_PORTS)
        if (command == KILL_SWITCH_ON) {
            change("Enhanced Kill Switch")
            killSwitchSet = true
            if (!reloadIgnored) killSwitchInUse = true
            if (radioOnAtReload) radioStuckOn = true
            return ok("")
        }
        if (command == "cat /etc/glversion && grep '^DISTRIB_RELEASE=' /etc/openwrt_release") {
            return ok("$glVersion\nDISTRIB_RELEASE='$openwrtRelease'\n")
        }
        COMMAND_LOOKUP.matchEntire(command)?.let { lookup ->
            val names = lookup.groupValues[1].split(" ")
            return ok(names.filter { it in absentCommands }.joinToString("") { "$it\n" })
        }
        if (command == "cat /proc/uptime") return ok(if (uptimeBroken) "" else "%.2f 100.00\n".format(uptime))
        if (command == "cat /proc/sys/kernel/random/boot_id") return ok("$bootId\n")
        if (command == "poweroff") {
            if (!poweroffIgnored) poweredOff = true
            return ok("")
        }
        Regex("""\[ -e '([^']+)' ]""").matchEntire(command)?.let {
            val path = it.groupValues[1]
            val found = path in files || files.keys.any { key -> key.startsWith("$path/") }
            return Output(if (found) 0 else 1, ByteArray(0), "")
        }
        Regex("""if \[ -e (\S+) ]; then cat \S+; else exit 3; fi""").matchEntire(command)?.let {
            val file = files[it.groupValues[1]] ?: return Output(3, ByteArray(0), "")
            return Output(0, file, "")
        }
        Regex("""umask 077 && .* && cat > (\S+)\.new && chmod (\d+) .*""").matchEntire(command)?.let {
            freed(files.put(it.groupValues[1], input!!))
            modes[it.groupValues[1]] = it.groupValues[2]
            return ok("")
        }
        if (command == "[ -d /etc/churn ] || exit 3; ls -lnd /etc/churn && ls -lnA /etc/churn") return churnListing()
        if (command.startsWith("[ -L /etc/churn/zeros ] || exit 3\n")) {
            val target = zerosLink ?: return Output(3, ByteArray(0), "")
            // As find lists them for an upgrade, through the folder that a keep file or sysupgrade.conf names, once.
            val listed = sysupgrade.lines() + keepFileLines().orEmpty()
            val kept = listOf("/etc/churn/zeros").filter { "/etc/churn/" in listed }
            val zeroFiles = kept.map { "$it/0" }.filter { upgradeFollowsLinks }
            return ok("$target\n$churnFolderKb\n" + (kept + zeroFiles).joinToString("") { "$it\n" })
        }
        Regex("""grep -qxF (\S+) /lib/upgrade/keep\.d/churn""").matchEntire(command)?.let {
            val lines = keepFileLines()
                ?: return Output(2, ByteArray(0), "grep: ${Router.KEEP_FILE}: No such file or directory\n")
            return Output(if (it.groupValues[1] in lines) 0 else 1, ByteArray(0), "")
        }
        if (command == Router.SYSUPGRADE_LINES_GONE) {
            dropUpgradeLine("/etc/churn/")
            dropUpgradeLine(Router.FIREWALL)
            return ok("")
        }
        if (command == "id -u dnsmasq") return ok("$dnsmasqUid\n")
        if (command == "id -u dnsmasq_vpn") return ok("456\n")
        if (DNS_SERVERS.matches(command)) return ok(dnsServers.joinToString("") { "$it\n" })
        // A new file, of root's.
        Regex("""umask 022 && cat > (\S+)\.new && mv \S+ \S+""").matchEntire(command)?.let {
            freed(files.put(it.groupValues[1], input!!))
            cardFileModes.remove(it.groupValues[1])
            return ok("")
        }
        // A copy, which keeps the file's mode, owner and group.
        Regex("""cp -p (\S+) \S+\.new && cat > \S+\.new && mv \S+ \S+""").matchEntire(command)?.let {
            val path = it.groupValues[1]
            if (path !in files) return Output(1, ByteArray(0), "cp: can't stat '$path': No such file or directory\n")
            val before = files.put(path, input!!)
            if (path == ESIM_IMEI && esimManagerKeepsImei) files[path] = before!! else freed(before)
            if (copyDropsModes) cardFileModes.remove(path)
            return ok("")
        }
        if (command == "ls -lnA /etc/config/cellular") return cellularListing()
        if (command == "fw4 reload") return fw4Reload()
        if (command == "uci set 'kmwan.modem_cpu.disabled=1' && uci commit 'kmwan'") {
            if (kmwanSimMissing) return Output(1, ByteArray(0), "uci: Invalid argument\n")
            kmwanSimDisabled = "1"
            return ok("")
        }
        if (command == "/etc/init.d/kmwan restart") return restartKmwan()
        if (command == "if [ -e /proc/gl-kmwan/config ]; then cat /proc/gl-kmwan/config; fi") {
            // In the format that GL's scripts' parse implies (inferred): the interface, then `:`.
            val wan = "wan: eth0\n".takeIf { wiredUplink }
            return ok("${"modem_cpu: $simDevice\n".takeIf { kmwanHoldsSim } ?: ""}${wan ?: ""}")
        }
        if (command == "sh /etc/churn/restore.sh") return restore()
        if (command == "rm -f ${Router.FIREWALL} && fw4 reload") {
            freed(files.remove(Router.FIREWALL))
            return fw4Reload()
        }
        if (command == "nft list ruleset | grep -F -e 'redirect to :2153' -e 'lan_drop_leaked_dns'") {
            // Churn's own redirect, which holds no device's lookups, doesn't count.
            val churns = "meta skuid $dnsmasqUid meta mark & 0x0000f000 == 0x00001000 meta l4proto { tcp, udp } " +
                "th dport 53 counter packets 0 bytes 0 redirect to :2153"
            val lines = glDnsRules + listOfNotNull(churns.takeIf { "churn_dns" in loadedChains })
            return Output(if (lines.isEmpty()) 1 else 0, lines.joinToString("") { "$it\n" }.toByteArray(), "")
        }
        if (command == "nft -f -" && input?.toString(Charsets.UTF_8) == LEAK_COUNTERS) {
            leakCounters = LeakCounters()
            return ok("")
        }
        if (command == "nft delete table inet churn_watch") {
            leakCounters ?: return Output(1, ByteArray(0), "Error: No such file or directory")
            leakCounters = null
            return ok("")
        }
        if (command.startsWith("cd /sys/class/net || exit 1\n")) return simTraffic()
        if (command.startsWith("h=\$(wg show all latest-handshakes) || exit 1\n")) return tunnelClock()
        if (command == CHURN_CHAINS) {
            val chains = listOf("churn_sim", "churn_route", "churn_dns").filter { it in loadedChains }
            return ok(chains.joinToString("") { "$it\n" })
        }
        if (command == FIREWALL_LOADED) {
            val all = listOf("churn_sim", "churn_route", "churn_dns").all { it in loadedChains }
            return Output(if (all) 0 else 1, ByteArray(0), "")
        }
        // The app turns GL's flash system log off by deleting its uci setting, then reloads the log service.
        if (command == "uci delete 'system.@system[0].log_file' && uci commit system") {
            logFile = null
            return ok("")
        }
        if (LOG_FOLLOWERS.matches(command)) {
            // As OpenWrt's log service starts it (inferred).
            val logread = (logFile ?: "/etc/sys_log".takeIf { logreadStuck })?.takeIf { !logreadMissing }
                ?.let { "/sbin/logread -f -F $it -p /var/run/logread.0.pid" }
            return Output(if (logread == null) 1 else 0, (logread?.let { "$it\n" } ?: "").toByteArray(), "")
        }
        if (command == "[ -s $ESIM_LOG ] || exit 3; date -r $ESIM_LOG +%s; tail -n 20 $ESIM_LOG") {
            val log = files[ESIM_LOG]?.takeIf { it.isNotEmpty() } ?: return Output(3, ByteArray(0), "")
            val tail = log.toString(Charsets.UTF_8).split("\n").takeLast(21).joinToString("\n")
            return ok("$esimLogWritten\n$tail")
        }
        if (OVERLAY.matches(command)) {
            val reserve = reservedClusters.takeIf { overlayType == "ext4" } ?: ""
            return ok(overlayType?.let { "$overlayDevice $it $reserve\n" } ?: "\n")
        }
        if (command == "find /etc -type f -mmin -2 2>/dev/null") return ok(etcWritten.joinToString("") { "$it\n" })
        if (command.startsWith("sync\nset -- /overlay/churn-zeros /overlay/churn-fill.*")) {
            val count = listOf(zeroFilesKb, fillFilesKb).count { it > 0 }
            return ok("$count\n${zeroFilesKb + fillFilesKb}\n")
        }
        if (command.startsWith("sync; df -k /overlay")) return ok("$overlayFreeKb\n")
        if (command.startsWith("sync\ndev=") && command.endsWith("/lifetime_write_kbytes")) {
            return ok("$lifetimeWrittenKb\n")
        }
        if (command == "cat /sys/block/mmcblk0/device/life_time /sys/block/mmcblk0/device/pre_eol_info") {
            return ok("$flashLifeTime\n$flashPreEol\n")
        }
        if (command == "/etc/init.d/log reload") {
            if (radioOnAtReload) radioStuckOn = true
            return ok("")
        }
        // GL's eSIM manager keeps one record file per chip under /root/esim/db, named by a 32-digit id.
        Regex("""find (\S+/db) -maxdepth 1 -type f 2>/dev/null""").matchEntire(command)?.let {
            val dir = "${it.groupValues[1]}/"
            return ok(files.keys.filter { key -> key.startsWith(dir) }.joinToString("") { key -> "$key\n" })
        }
        // The debug log's read of GL's eSIM manager's log, as Router.esimLog describes it.
        ESIM_LOG_READ.matchEntire(command)?.let {
            val (count, from, head, max) = it.destructured
            val log = files[ESIM_LOG] ?: ByteArray(0)
            val start = if (md5(log, count.toInt()) == head && log.size >= from.toInt()) from.toInt() else 0
            val part = log.copyOfRange(log.size - minOf(log.size - start, max.toInt()), log.size)
            return Output(0, "$time\n${log.size} ${md5(log, 64)} $start\n".toByteArray() + part, "")
        }
        Regex(""": > (\S+)""").matchEntire(command)?.let {
            freed(files.put(it.groupValues[1], ByteArray(0)))
            return ok("")
        }
        // The free-space overwrite writes /overlay/churn-fill.* parts, kept as zero files; its effect is not in the files.
        if ("/overlay/churn-fill." in command) {
            freeSpaceOverwritten = true
            zerosLink = "/overlay/churn-zeros"
            // It deletes any fill files first, and keeps all but 512 MB of the free space in zero files. What deleted
            // files held is overwritten, unless the fill fell short.
            fillFilesKb = 0
            // Writing all of the free space takes its time, as does turning the journal over.
            lifetimeWrittenKb += overlayFreeKb + journalTurnoverKb
            clock += (overlayFreeKb + journalTurnoverKb) * 1000 / flashWriteKbPerSecond
            if (!overwriteFillFallsShort) freeSpace.clear()
            zeroFilesKb = maxOf(0, zeroFilesKb + overlayFreeKb - overwriteKeepsFreeKb)
            // Only an overwrite broken against H15 gets here: 4 kB files it didn't delete.
            if (overwriteLeavesFillFiles) fillFilesKb = 1_200
            // Only an overwrite broken against H13 gets here.
            if (overwriteLeavesReserveOff) reservedClusters = 0
            // Only a firmware broken against H14 gets here.
            if (overwriteCutsSimMap) files[SIM_MAP]?.let { files[SIM_MAP] = it.copyOf(it.size / 2) }
            val turnover = "ext4's journal turned over with 5 rounds of 4096 folders, writing $journalTurnoverKb kB\n"
            // Only a firmware broken against H21 gets here.
            if (overwriteFillFallsShort) return Output(6, "1024 kB free after the fill\n$turnover".toByteArray(), "")
            return ok("0 kB free after the fill\n$turnover")
        }
        if (command == NUMBERS_IN_FILES) {
            val texts = input!!.toString(Charsets.UTF_8).lines().mapNotNull { files[it]?.toString(Charsets.ISO_8859_1) }
            val numbers = texts.flatMap { text -> Regex("[0-9]+").findAll(text).map { it.value } }
                .filter { it.length == 15 || it.length in 18..20 }
            return ok(numbers.toSortedSet().joinToString("") { "$it\n" })
        }
        // The dry run's answer larger than the SSH connection's window.
        Regex("""dd if=/dev/zero bs=1024 count=(\d+) 2>/dev/null""").matchEntire(command)?.let {
            return Output(0, ByteArray(it.groupValues[1].toInt() * 1024), "")
        }
        if (command.startsWith("t=/tmp/churn-numbers\n")) {
            val numbers = input!!.toString(Charsets.UTF_8).lines().filter { it.isNotEmpty() }
            numbersCounted += numbers
            val inFiles = files.values.toList()
            // The directories' blocks hold the names of the files in them.
            val names = files.keys.map { it.substringAfterLast('/').toByteArray() }
            // Only a read broken against H10 and H11, or against the probe's check, gets here.
            val raw = if (rawReadFindsNothing) emptyList() else inFiles + names + freeSpace + metadata
            return ok(numbers.joinToString("") { "${count(raw, it)} ${count(inFiles, it)}\n" })
        }
        // The removal test's probe: a file written, written anew and kept, and one deleted.
        LEAVE_PROBE.matchEntire(command)?.let {
            val (before, kept, deleted, after) = it.destructured
            removeProbe()
            val held = before.replace(' ', '\n') + "\n"
            files["$PROBE/$kept"] = (after.replace(' ', '\n') + "\n").toByteArray()
            // What the directory's block held before the delete, and the file before the write.
            freed(deleted.toByteArray())
            freed(held.toByteArray())
            // Only a file system broken against H22 or H23 gets here.
            if (journalKeepsNames) metadata += deleted.toByteArray()
            if (inlineData) metadata += held.toByteArray()
            return ok("")
        }
        if (command == "rm -rf $PROBE") {
            removeProbe()
            return ok("")
        }
        Regex("""rm -f (.+)""").matchEntire(command)?.let {
            val paths = shellWords(it.groupValues[1]) ?: error("Unexpected command: $command")
            paths.forEach { path -> freed(files.remove(path)) }
            return ok("")
        }
        error("Unexpected command: $command")
    }

    /**
     * Loads the chains of Churn's rules file, all or, if [fw4Rejects], none: a reload that fails keeps the rules
     * loaded before. Like GL's fw4, it warns about GL's own options.
     */
    private fun fw4Reload(): Output {
        change("firewall")
        if (radioOnAtReload) radioStuckOn = true
        if (Router.FIREWALL in files && fw4Rejects) return Output(1, ByteArray(0), "Error: syntax error")
        loadedChains.clear()
        loadChurnChains()
        return Output(0, ByteArray(0), "[!] Section glblock option 'reload' is not supported by fw4")
    }

    /** Adds the chains of Churn's rules file, if it is there, to [loadedChains]. */
    private fun loadChurnChains() {
        val file = files[Router.FIREWALL]?.toString(Charsets.UTF_8) ?: return
        loadedChains += Regex("""chain (\w+) \{""").findAll(file).map { it.groupValues[1] }
    }

    /**
     * Counts the SIM's traffic since it was last counted, at [trafficAt], up to now, and notes when the router goes
     * online, which the cellular manager follows airplane mode for, or offline.
     */
    private fun countTraffic() {
        val online = !airplaneModeInUse
        val since = onlineAt
        if (online && since != null) {
            val remade = tunnelRemadeAfter?.let { since + it }?.takeIf { it > trafficAt && it <= clock }
            if (remade != null) {
                wireguard(wireguardMessages(remade - since) - wireguardMessages(trafficAt - since))
                tunnelIndex++
                wireguardBytes = 0
            }
            wireguard(wireguardMessages(clock - since) - wireguardMessages(maxOf(trafficAt, remade ?: 0L) - since))
            // Both need WireGuard's packets to get past Churn's rules.
            if (vpnTunnel != null && tunnelUp && !wireguardUnmarked && clock - since >= handshakeMillis) {
                latestHandshake = START_TIME + (since + handshakeMillis) / 1000
                val synced = clockSyncMillis?.let { maxOf(it, handshakeMillis) }?.takeIf { clock - since >= it }
                synced?.let { clockUpdated = START_TIME + (since + it) / 1000 }
            }
        }
        if (online && since == null) goOnline()
        if (!online) {
            onlineAt = null
            kmwanPingingSince = null
        }
        kmwanPing()
        trafficAt = clock
    }

    /**
     * Counts the pings that kmwan's module sent over the SIM since they were last counted: the four of its tracks
     * together once a second, the first at once, none of them through netfilter's postrouting hook (verified).
     */
    private fun kmwanPing() {
        val since = kmwanPingingSince ?: return
        val due = 4 * (1 + (clock - since) / 1000)
        send(due - kmwanPings)
        kmwanPings = due
    }

    /** Starts kmwan's pings over the SIM, which is online. */
    private fun startKmwanPings() {
        kmwanPingingSince = clock
        kmwanPings = 0
    }

    /**
     * Restarts kmwan as its init script does: the module drops every member and takes up those enabled whose
     * interface is up. The restart also reloads the network, and its script calls `gen_weight_route`, which
     * kmwan.sh doesn't define, so it may fail even when it worked (inferred).
     */
    private fun restartKmwan(): Output {
        change("connection check")
        if (radioOnAtReload) radioStuckOn = true
        if (!kmwanRestartIgnored) {
            kmwanHoldsSim = onlineAt != null && kmwanSimEnabled
            kmwanPingingSince = null
            if (kmwanHoldsSim) startKmwanPings()
        }
        return Output(127, ByteArray(0), "/etc/init.d/kmwan: line 66: gen_weight_route: not found\n")
    }

    /** Whether GL's settings have its connection check's member for the SIM enabled. */
    private val kmwanSimEnabled get() = !kmwanSimMissing && kmwanSimDisabled != "1"

    /** How many messages WireGuard sends in the first [millis] after the router went online. */
    private fun wireguardMessages(millis: Long) =
        if (millis < handshakeMillis) 0L else 1 + (millis - handshakeMillis) * wireguardPerSecond / 1000

    /** Counts [messages] of WireGuard's, with the mark that lets them past Churn's rules. */
    private fun wireguard(messages: Long) {
        val bytes = messages * (wireguardMessageBytes + if (tunnelOverIpv6) IPV6_UDP_HEADERS else IPV4_UDP_HEADERS)
        // WireGuard counts them once the firewall has them, whatever it does with them.
        wireguardBytes += messages * wireguardMessageBytes
        leakCounters?.let { it.tried = it.tried.plus(messages, bytes) }
        if (wireguardUnmarked) return
        leakCounters?.let {
            if (tunnelOverIpv6) {
                it.passed6 = it.passed6.plus(messages, bytes)
            } else {
                it.passed4 = it.passed4.plus(messages, bytes)
            }
        }
        if (fragmentsWireguard) fragmentsMade += 2 * messages
        send(if (fragmentsWireguard) 2 * messages else messages)
    }

    /**
     * Starts the router's time online: kmwan's pings while its module holds the SIM, which it takes up now if its
     * member for the SIM is enabled, the router's own packets that Churn's rules drop, and any that leave past them.
     */
    private fun goOnline() {
        onlineAt = clock
        if (kmwanSimEnabled) kmwanHoldsSim = true
        if (kmwanHoldsSim) startKmwanPings()
        if (remakesInterface) {
            simIndexes[simDevice] = 99
            simSent[simDevice] = 0
        }
        val tried = droppedGoingOnline + markedGoingOnline
        leakCounters?.let {
            it.tried = it.tried.plus(tried, tried * PING_BYTES)
            it.passed4 = it.passed4.plus(markedGoingOnline, markedGoingOnline * PING_BYTES)
        }
        send(markedGoingOnline + unseenGoingOnline)
    }

    /** Counts [packets] that left over the SIM's interface that GL's cellular interface uses. */
    private fun send(packets: Long) {
        simSent.computeIfPresent(simDevice) { _, sent -> sent + packets }
    }

    private fun Count.plus(packets: Long, bytes: Long) = Count(this.packets + packets, this.bytes + bytes)

    /** The SIM's traffic as [Router.simTraffic] reads it, with nft's listing of the leak watch's table. */
    private fun simTraffic(): Output {
        val counters = leakCounters ?: return Output(1, ByteArray(0), "Error: No such file or directory")
        fun counter(count: Count, name: String) =
            "counter packets ${count.packets} bytes ${count.bytes} comment \"$name\""
        fun wireguardLine(at: String) = vpnTunnel?.takeIf { tunnelUp }
            ?.let { "wireguard $at $it:$tunnelIndex $wireguardBytes\n" } ?: ""
        val devices = SIM_INTERFACES.joinToString("") { "$it/ifindex ${simIndexes[it]}\n" } +
            SIM_INTERFACES.joinToString("") { "$it/statistics/tx_packets ${simSent[it]}\n" } + wireguardLine("before")
        // WireGuard's packet comes before nft's listing at one read, and after it at the next.
        val during = wireguardWhileRead && onlineAt != null
        val early = during && readsWhileOnline++ % 2 == 0
        if (early) wireguard(1)
        val listing = devices +
            "table inet churn_watch {\n\tchain tried {\n" +
            "\t\ttype filter hook postrouting priority filter - 1; policy accept;\n" +
            "\t\toifname \"rmnet_data*\" ${counter(counters.tried, "tried")}\n\t}\n\n\tchain passed {\n" +
            "\t\ttype filter hook postrouting priority filter + 1; policy accept;\n" +
            "\t\toifname \"rmnet_data*\" meta nfproto ipv4 ${counter(counters.passed4, "passed4")}\n" +
            "\t\toifname \"rmnet_data*\" meta nfproto ipv6 ${counter(counters.passed6, "passed6")}\n\t}\n}\n"
        if (during && !early) wireguard(1)
        return ok(listing + wireguardLine("after") + "fragments $fragmentsMade\nfragments 0\n")
    }

    /** WireGuard's latest handshake and chrony's reference, as [Router.tunnelClock] reads them. */
    private fun tunnelClock(): Output {
        val reference = when {
            chronyLocal -> "7F7F0101 $time.000000000"
            else -> clockUpdated?.let { "C000027B $it.000000000" } ?: "00000000 0.000000000"
        }
        return ok("handshake $latestHandshake\nclock $reference\n")
    }

    private fun at(command: String): Output {
        if (!modemAnswers) return Output(1, ByteArray(0), "modem not ready")
        atAnswers[command]?.let { return atOk(it) }
        val imeiWrite = Regex("""AT\+EGMR=1,(7|11),"(\d{15})"""").matchEntire(command)
        return when {
            command == "ATI" -> atOk("Quectel\r\nRG650V-EU\r\nRevision: $modemRevision")
            command == "AT+CFUN?" -> atOk("+CFUN: $radio")
            command == "AT+EGMR=0,7" -> atOk("+EGMR: \"$imei1\"")
            command == "AT+EGMR=0,11" -> atOk("+EGMR: \"$imei2\"")
            imeiWrite != null && imeiWritesRefused -> ok("\r\nERROR\r\n")
            imeiWrite?.groupValues?.get(1) == "11" && imei2WriteRefused -> ok("\r\nERROR\r\n")
            imeiWrite != null && imeiWritesIgnored -> atOk()
            imeiWrite != null -> {
                val (item, imei) = imeiWrite.destructured
                change("IMEI $item")
                if (savedImeis == null) savedImeis = ImeiPair(imei1, imei2)
                if (item == "7") imei1 = imei else imei2 = imei
                atOk()
            }
            command == "AT+QPRTPARA=1" -> {
                if (!imeiSaveIgnored) savedImeis = null
                atOk()
            }
            command == "AT+QSIMTYPE=\"slot2\"" -> atOk("+QSIMTYPE: \"slot2\",${slot2.type}")
            // The test commands as our Mudi 7 answered them, shortened.
            command == "AT+CFUN=?" -> atOk("+CFUN: (0,1,4),(0,1)")
            command == "AT+QCFG=?" -> atOk("+QCFG: \"rrc\",(0-5)\r\n+QCFG: \"data_interface\",(0,1),(0,1)")
            command == "AT+QNWCFG=?" -> atOk("+QNWCFG: \"data_path\",(0,1)\r\n+QNWCFG: \"data_roaming\",(0,1)")
            else -> ok("\r\nERROR\r\n")
        }
    }

    private fun cardAt(slot: Int, command: String): Output {
        val card = when {
            // As if no card were in. For the SIM 1 tray that is the worst a swap that asks too early could get, and
            // step3StopsWhileTheCardIsOffIfTheSim1TrayHoldsACard then fails.
            !modemAnswers -> null
            slot == 1 -> tray1Card
            slot2 == Slot2.SIM2 && !esimAnswersOnTray -> trayCard
            clock < esimReloadsUntil -> null
            else -> esimProfile?.let { Card(it, "260010000000001") }
                ?: Card(Router.PLACEHOLDER_ICCID, Router.TEST_IMSI)
        }
        // GL's channel repeats each command before the card's answer (verified).
        val data = command + "\r\r\n" + when {
            card == null -> "\r\n+CME ERROR: 10\r\n"
            command == "AT+CPIN?" -> "\r\n+CPIN: ${if (card.pinLocked) "SIM PIN" else "READY"}\r\n\r\nOK\r\n"
            command == "AT+ICCID" -> "\r\n+ICCID: ${card.iccid}\r\n\r\nOK\r\n"
            command == "AT+CIMI" -> "\r\n${card.imsi}\r\n\r\nOK\r\n"
            else -> "\r\nERROR\r\n"
        }
        return ok(JSONObject().put("data", data).put("channel_status", true).toString(1))
    }

    /**
     * GL's eSIM manager disables only the enabled profile the request names, and only while slot 2 is on the eSIM
     * (inferred). The swap always meets both, so only a broken swap sends another request. That still gets `code` 200,
     * as GL answered even when it logged an error, and the swap notices only that the profile stays enabled. So does a
     * request GL's eSIM manager ignores.
     */
    private fun disable(request: JSONObject): Output {
        if (esimRequestsIgnored > 0) {
            esimRequestsIgnored--
        } else if (slot2 == Slot2.ESIM && request.getString("iccid") == esimProfile) {
            change("eSIM profile")
            esimProfile = null
            esimReloadsUntil = clock + esimReloadMillis
        }
        return ok("""{"tx_id":"","code":200,"message":"ok"}""")
    }

    private fun setFeatureConfig(request: JSONObject): Output {
        check(request.getString("location_id") == LOCATION_ID && request.getString("bus") == "cpu")
        val failover = request.getJSONObject("data").getJSONObject("failover")
        switchTimes += clock
        val refused = ok("{\n\t\"ok\": false,\n\t\"error\": \"$switchError\"\n}\n")
        if (request.has("slot")) {
            if (slot2SwitchesRefused > 0) {
                slot2SwitchesRefused--
                return refused
            }
            val type = failover.getJSONArray("slot_type").getJSONObject(1).getInt("type")
            change("slot 2")
            slot2 = Slot2.entries.first { it.type == type }
        } else {
            if (activeSlotSwitchesRefused > 0) {
                activeSlotSwitchesRefused--
                return refused
            }
            check(failover.getBoolean("esim2_enable") == (slot2 == Slot2.ESIM))
            change("active slot")
            activeSlot = failover.getInt("current_sim")
        }
        return ok("{\n\t\"ok\": true,\n\t\"changed\": true\n}\n")
    }

    private fun uciGet(key: String): Output = if (key.substringBefore('.') in brokenConfigs) {
        Output(1, ByteArray(0), "$UCI_PARSE_ERROR\n")
    } else if (key in uciAnswers) {
        uciAnswers[key]?.let { ok("$it\n") } ?: notFound()
    } else when (key) {
        "glconfig.general.airplane_mode" -> ok(if (airplaneMode) "1\n" else "0\n")
        "gl_timer.reboot.enable" -> ok(if (scheduledReboot) "1\n" else "0\n")
        "network.modem_cpu.dds_id" -> ok("$activeSlot\n")
        "system.@system[0].log_file" -> logFile?.let { ok("$it\n") } ?: notFound()
        "network.modem_cpu.iccid" -> modemCpuIccid?.let { ok("$it\n") } ?: notFound()
        "kmwan.modem_cpu.tracks" -> ok("ping,1.1.1.1 ping,8.8.8.8 ping,208.67.222.222 ping,208.67.220.220\n")
        "kmwan.modem_cpu.disabled" -> kmwanSimDisabled?.takeIf { !kmwanSimMissing }?.let { ok("$it\n") } ?: notFound()
        "route_policy.@default[0]" -> ok("default\n")
        "route_policy.@default[0].enabled" -> ok(if (killSwitchSet) "0\n" else "1\n")
        "network.vpn_to_main" -> if (killSwitchSet) notFound() else ok("rule\n")
        "network.wgclient1" -> ok("interface\n")
        // The tunnel's WireGuard peer and its IP Masquerading, as our Mudi 7 listed them.
        "network.wgclient1.config" -> ok("peer_2010\n")
        "wireguard.peer_2010.masq" -> ok("1\n")
        // Only for ignoresATunnelThatIsNotWireGuard: with the interface present, only the WireGuard check can reject
        // that tunnel.
        "network.ovpnclient1" -> ok("interface\n")
        else -> notFound()
    }

    /** `uci get`'s answer for a setting that isn't there, on stderr as OpenWrt's uci writes its errors. */
    private fun notFound() = Output(1, ByteArray(0), "$uciNotFound\n")

    /**
     * As our Mudi 7 showed it with one WireGuard tunnel, shortened. GL's process policies name the tunnel's interface
     * too; they stay here without a tunnel or with another interface, so that seesARouterWithoutVpn,
     * ignoresATunnelWithoutItsInterface and step1ChangesNothingWithoutAVpn fail if the app counts them as a tunnel.
     * As on our router, they have no `via_type`, so the app skips them both for their section type and as not
     * WireGuard; those tests fail only if both checks are gone.
     */
    private fun routePolicy() = buildString {
        appendLine("route_policy.global=policy")
        appendLine("route_policy.@default[0]=default")
        appendLine("route_policy.@default[0].via='novpn'")
        appendLine("route_policy.@default[0].enabled='${if (killSwitchSet) 0 else 1}'")
        vpnTunnel?.let {
            appendLine("route_policy.@rule[0]=rule")
            appendLine("route_policy.@rule[0].enabled='${if (tunnelOn) 1 else 0}'")
            appendLine("route_policy.@rule[0].name='Tunnel 1'")
            appendLine("route_policy.@rule[0].via_type='$vpnType'")
            appendLine("route_policy.@rule[0].via='$it'")
        }
        appendLine("route_policy.gl_process=rule_process")
        appendLine("route_policy.gl_process.via='wgclient1'")
    }

    /**
     * As our Mudi 7 listed them with the Enhanced Kill Switch on and a WireGuard tunnel up, or with the tunnel down,
     * which drops the rule to its table 1001. With the switch off, GL adds the rule at priority 9000; that it drops
     * the blackholes then is a guess.
     */
    private fun ipRules() = buildString {
        append("0:\tfrom all lookup local\n1:\tfrom all iif lo lookup 16800\n")
        append("800:\tfrom all lookup 9910 suppress_prefixlength 0\n")
        if (vpnTunnel != null && tunnelUp) append("6000:\tfrom all fwmark 0x1000/0xf000 lookup 1001\n")
        append("6000:\tfrom all fwmark 0x8000/0xf000 lookup main\n")
        if (killSwitchInUse) {
            append("9910:\tnot from all fwmark 0/0xf000 blackhole\n9920:\tfrom all iif br-lan blackhole\n")
        } else {
            append("9000:\tnot from all fwmark 0/0xf000 lookup main\n")
        }
        append("32766:\tfrom all lookup main\n32767:\tfrom all lookup default\n")
    }

    /**
     * GL's Wi-Fi settings as `uci show wireless` listed them on our Mudi 7, with other names and keys, and without
     * the options that the app doesn't read. A guest network's name looks like a setting that the app reads.
     */
    private fun wirelessSettings() = buildString {
        fun network(name: String, radio: String) {
            appendLine("wireless.$name=wifi-iface")
            appendLine("wireless.$name.device='$radio'")
            appendLine("wireless.$name.mode='ap'")
            appendLine("wireless.$name.ssid='${if (name.startsWith("guest")) WIFI_GUEST_NAME else WIFI_NAME}'")
            appendLine("wireless.$name.key='$WIFI_KEY'")
            appendLine("wireless.$name.disabled='${if (name in wifiNetworksOn) 0 else 1}'")
        }
        for ((radio, name) in listOf("wifi0" to "wifi2g", "wifi1" to "wifi5g", "wifi2" to "wifi6g")) {
            appendLine("wireless.$radio=wifi-device")
            appendLine("wireless.$radio.disabled='${if (radio in wifiRadiosOff) 1 else 0}'")
            network(name, radio)
        }
        for ((radio, name) in listOf("wifi0" to "guest2g", "wifi1" to "guest5g", "wifi2" to "guest6g")) {
            network(name, radio)
        }
    }

    /**
     * The main routing table as our Mudi 7 listed it while online over the SIM, with other addresses. In airplane
     * mode the cellular interface is down, and its routes are gone (inferred).
     */
    private fun mainRoutes(): String {
        val sim = "default via $SIM_GATEWAY dev rmnet_data0 proto static src $SIM_ADDRESS metric 1 mtu 1500\n" +
            SIM_DNS.sorted().joinToString("") { "$it dev rmnet_data0 proto static scope link metric 1\n" } +
            "10.0.0.0/30 dev rmnet_data0 proto kernel scope link src $SIM_ADDRESS\n"
        val lan = "169.254.21.0/24 dev ecm0 proto kernel scope link src $USB_ADDRESS\n" +
            "192.168.8.0/24 dev br-lan proto kernel scope link src $LAN_ADDRESS\n"
        val wan = "default via 192.168.1.1 dev eth0 proto static src $WAN_ADDRESS metric 10\n".takeIf { wiredUplink }
        val kept = sim.lines().first().takeIf { keepsSimRoute }?.let { "$it\n" }
        return (if (airplaneModeInUse) kept.orEmpty() + lan else sim + lan) + wan.orEmpty()
    }

    /**
     * `ifstatus` of the network interface [name], shortened, as OpenWrt's netifd gives it: while the interface is up,
     * with its device, its addresses, its route and its DNS servers.
     */
    private fun interfaceStatus(name: String): Output {
        val (up, device) = when (name) {
            vpnTunnel -> tunnelUp to name
            "modem_cpu" -> !airplaneModeInUse to simDevice
            else -> return Output(1, "Interface $name not found\n".toByteArray(), "")
        }
        val addresses = if (name == "modem_cpu") {
            mapOf(
                "ipv4-address" to listOf(mapOf("address" to SIM_ADDRESS, "mask" to 30)),
                "ipv6-address" to listOf(mapOf("address" to SIM_IPV6, "mask" to 64)),
                "route" to listOf(mapOf("target" to "0.0.0.0", "mask" to 0, "nexthop" to SIM_GATEWAY)),
                "dns-server" to SIM_DNS + SIM_IPV6_DNS,
            )
        } else {
            mapOf(
                "ipv4-address" to listOf(mapOf("address" to TUNNEL_ADDRESS, "mask" to 32)),
                "ipv6-address" to listOf(mapOf("address" to TUNNEL_IPV6, "mask" to 128)),
                "dns-server" to listOf(TUNNEL_DNS),
            )
        }
        val status = mapOf("up" to up, "pending" to false, "available" to true) +
            if (up) mapOf("l3_device" to device) + addresses else emptyMap()
        return ok(JSONObject(status).toString(1))
    }

    /** A line's fields, as awk splits them. */
    private fun fields(line: String) = line.trim().split(Regex("\\s+")).filter(String::isNotEmpty)

    /** The MD5 sum of the first [count] bytes of [bytes], or of all of them if there are fewer. */
    private fun md5(bytes: ByteArray, count: Int) =
        MessageDigest.getInstance("MD5").digest(bytes.take(count).toByteArray()).joinToString("") { "%02x".format(it) }

    private fun change(what: String) {
        changes += "$what at ${uptime.toInt()} s"
        if (!airplaneModeInUse || radio != 4) unsafe += what
    }

    /**
     * restore.sh as [Router.restoreFactoryImeis] runs it, by its effects as the script in the app's assets has them:
     * airplane mode on, the factory IMEIs written and saved, Churn's record of the card deleted, the factory IMEI 1 as
     * the eSIM manager's own IMEI, if it has the file, GL's setting for the system log put back, the zero files
     * deleted, GL's setting for its connection check over the SIM put back, Churn's firewall rules removed, Churn's
     * keep file and any lines in /etc/sysupgrade.conf from earlier versions of the app deleted and, last, Churn's
     * folder deleted.
     */
    private fun restore(): Output {
        // Only an app that runs restore.sh on a router it didn't set up gets here.
        val factory = files["/etc/churn/factory"]?.toString(Charsets.UTF_8)?.lines()?.takeIf { it.size >= 2 }
            ?: return Output(1, ByteArray(0), "Can't read /etc/churn/factory.\n")
        airplaneMode = true
        // Only a modem whose radio stays on gets here.
        if (radio != 4) return Output(1, ByteArray(0), "The radio didn't turn off, so the IMEIs are unchanged.\n")
        if (!restoreKeepsImeis) {
            change("IMEI 7")
            imei1 = factory[0]
            change("IMEI 11")
            imei2 = factory[1]
            savedImeis = null
        }
        freed(files.remove("/etc/churn/card"))
        if (!restoreKeepsEsimImei && ESIM_IMEI in files) freed(files.put(ESIM_IMEI, factory[0].toByteArray()))
        if (!restoreKeepsLogOff) {
            files.remove("/etc/churn/log_file")?.let {
                freed(it)
                logFile = it.toString(Charsets.UTF_8).trim()
            }
        }
        // The log service's logread opens the file, which the app deleted at its last clearing, and writes the log's
        // buffer to it: 64 kB, say.
        logFile?.takeIf { !logreadMissing && !logreadOpensNoFile }?.let {
            files[it] = (files[it] ?: ByteArray(0)) + logBuffer.toByteArray()
            writtenKb += 64
        }
        zerosLink = null
        if (!restoreKeepsZeroFiles) {
            if (zeroFilesHeldOpen) heldKb += zeroFilesKb
            zeroFilesKb = 0
        }
        if (!restoreKeepsFillFiles) fillFilesKb = 0
        if (!restoreKeepsConnectionCheckOff) {
            files.remove("/etc/churn/kmwan")?.let {
                freed(it)
                kmwanSimDisabled = it.toString(Charsets.UTF_8).trim().ifEmpty { null }
            }
        }
        if (!restoreKeepsFirewallFile) freed(files.remove(Router.FIREWALL))
        if (!restoreKeepsChains) loadedChains.clear()
        if (!restoreKeepsKeepFile) freed(files.remove(Router.KEEP_FILE))
        dropUpgradeLine("/etc/churn/")
        dropUpgradeLine(Router.FIREWALL)
        if (!restoreKeepsFolder) files.keys.filter { it.startsWith("/etc/churn/") }.forEach { freed(files.remove(it)) }
        if (restoreEndsEarly) return ok("")
        return ok(
            "The factory IMEIs are back: IMEI 1 ${factory[0]}, IMEI 2 ${factory[1]}. GL's settings for saving the " +
                "system log and for its connection check are as before. Churn's zero files, firewall rules and " +
                "folder are removed. Airplane mode is on.\n",
        )
    }

    /** Deletes the removal test's probe, whose names and lines stay on the raw partition. */
    private fun removeProbe() {
        files.keys.filter { it.startsWith("$PROBE/") }.forEach { path ->
            freed(files.remove(path))
            freed(path.substringAfterLast('/').toByteArray())
        }
    }

    /** Keeps what a file held before it was deleted or replaced, [content], on the raw partition. */
    private fun freed(content: ByteArray?) {
        if (content != null && content.isNotEmpty()) freeSpace += content
    }

    /**
     * The words of [line] as the shell splits them, each quoted as [Router.quote] quotes it or not at all, or null if
     * an unquoted character such as `;`, `*` or `$` would have the shell do more than split them.
     */
    private fun shellWords(line: String): List<String>? {
        val word = """(?:'[^']*'|\\.|[A-Za-z0-9._/+=,:@%-])+"""
        if (!line.matches(Regex("$word(?: +$word)*"))) return null
        val part = Regex("""'([^']*)'|\\(.)|(.)""")
        return Regex(word).findAll(line).map { w ->
            part.findAll(w.value).joinToString("") { it.groupValues.drop(1).joinToString("") }
        }.toList()
    }

    /** How often [texts] hold [number], as a whole run of digits. */
    private fun count(texts: List<ByteArray>, number: String) =
        texts.sumOf { text -> Regex("[0-9]+").findAll(text.toString(Charsets.ISO_8859_1)).count { it.value == number } }

    /** Deletes [line] from /etc/sysupgrade.conf, as the app's and restore.sh's sed do. */
    private fun dropUpgradeLine(line: String) {
        sysupgrade = sysupgrade.lines().filter { it != line }.joinToString("\n")
    }

    /** The lines of Churn's keep file; null without the file. */
    private fun keepFileLines() = files[Router.KEEP_FILE]?.toString(Charsets.UTF_8)?.lines()

    private fun atOk(line: String? = null) = ok("\n\r\n" + (line?.let { "$it\r\n\r\n" } ?: "") + "OK\r\n\n")

    /** Churn's folder and its files as BusyBox's `ls -ln` lists them, with any time. */
    private fun churnListing(): Output {
        val names = files.keys.filter { it.startsWith("/etc/churn/") }.map { it.removePrefix("/etc/churn/") }
        if (names.isEmpty() && zerosLink == null) return Output(3, ByteArray(0), "")
        fun line(mode: String, size: Int, name: String) =
            "%-10s %4d %-8d %-8d %8d Nov  5 21:00 %s\n".format(mode, 1, churnOwner, 0, size, name)
        val modeNames = mapOf("600" to "-rw-------", "700" to "-rwx------")
        val text = line(churnFolderMode, 4096, "/etc/churn") + names.sorted().joinToString("") { name ->
            line(modeNames[modes["/etc/churn/$name"]] ?: "-rw-r--r--", files.getValue("/etc/churn/$name").size, name)
        } + (zerosLink?.let { line("lrwxrwxrwx", it.length, "zeros -> $it") } ?: "")
        return ok(text)
    }

    /** GL's folder of card files as BusyBox's `ls -ln` lists it, with any time. */
    private fun cellularListing(): Output {
        val paths = files.keys.filter { it.startsWith("/etc/config/cellular/") }.sorted()
        return ok(
            paths.joinToString("") { path ->
                val (mode, owner, group) = (cardFileModes[path] ?: "-rw-r--r-- 0 0").split(" ")
                val (size, name) = files.getValue(path).size to path.substringAfterLast('/')
                "%-10s %4d %-8s %-8s %8d Nov  5 21:00 %s\n".format(mode, 1, owner, group, size, name)
            },
        )
    }

    private fun ok(text: String) = Output(0, text.toByteArray(), "")

    companion object {
        const val LOCK = "exec 9>/var/lock/churn.lock && flock 9 && "
        const val LOCATION_ID = "bcpu_p0133_v2c7c"
        /** The overlay's free space without Churn's zero files, in kB: 2.9 GB, as on our router. */
        const val OVERLAY_FREE_KB = 2_900_000L

        const val SIM_MAP = "/etc/config/cellular/sim_map.json"
        const val APN_HISTORY = "/etc/config/cellular/history_apn_database.json"
        const val ESIM_DB = "/root/esim/db"
        const val ESIM_LOG = "/root/esim/log.txt"
        const val ESIM_IMEI = "/root/esim/imei"

        /** IMEI 1 of a card that the router had before, with the factory TAC. */
        const val EARLIER_IMEI1 = "356090211239992"

        /** What `uci get` answers for a setting in one of the [brokenConfigs], as OpenWrt's uci words a parse error. */
        const val UCI_PARSE_ERROR = "uci: Parse error (invalid command) at line 12, byte 1"

        /**
         * The addresses that the router's answers hold, other ones than our Mudi 7's: the SIM's while it is online,
         * over IPv4 and IPv6, its gateway's and its DNS servers'; the tunnel's own and its DNS server's; the
         * router's on the LAN, on the USB-C port and on a wired uplink; and the USB-C port's hardware address.
         */
        private const val SIM_ADDRESS = "10.0.0.2"
        private const val SIM_GATEWAY = "10.0.0.1"
        private const val SIM_IPV6 = "2001:db8:5c1:7e3:a0b1:c2d3:e4f5:617"
        private val SIM_DNS = listOf("198.51.100.53", "198.51.100.54")
        private const val SIM_IPV6_DNS = "2001:db8:5c1::53"
        private const val TUNNEL_ADDRESS = "10.66.12.34"
        private const val TUNNEL_IPV6 = "fd00:66::12:34"
        private const val TUNNEL_DNS = "10.66.0.1"
        private const val LAN_ADDRESS = "192.168.8.1"
        private const val USB_ADDRESS = "169.254.21.1"
        private const val WAN_ADDRESS = "192.168.1.2"
        private const val USB_MAC = "02:00:00:00:00:01"
        val ADDRESSES = SIM_DNS + listOf(SIM_ADDRESS, SIM_GATEWAY, SIM_IPV6, SIM_IPV6_DNS, TUNNEL_ADDRESS, TUNNEL_IPV6,
            TUNNEL_DNS, LAN_ADDRESS, USB_ADDRESS, WAN_ADDRESS, USB_MAC)

        /** Sunday, October 11, 2026, 11:17:08 UTC: the router's clock at [clock] 0. */
        private const val START_TIME = 1_791_717_428L

        /** The time at the start of a line of GL's eSIM manager's log, such as `Sun Oct 11 11:17:08 2026`. */
        private val ESIM_TIME = DateTimeFormatter.ofPattern("EEE MMM ppd HH:mm:ss yyyy", Locale.ROOT)
        private val ESIM_LOG_READ = Regex(
            """date \+%s; s=.*? count=(\d+) .*? o=(\d+); .*? = '([0-9a-f]*)' ] .* n=(\d+); .* tail -c .n """ + ESIM_LOG,
        )

        /**
         * How [Router.leaveProbe] leaves the removal test's probe: with the lines before, the names of the file kept
         * and of the one deleted, and the lines after.
         */
        private val LEAVE_PROBE = Regex(
            """rm -rf $PROBE && mkdir $PROBE && printf '%s\\n' ([0-9 ]+) > $PROBE/([0-9]+) && """ +
                """: > $PROBE/([0-9]+) && sync && rm -f $PROBE/\3 && printf '%s\\n' ([0-9 ]+) > $PROBE/\2\.new && """ +
                """mv $PROBE/\2\.new $PROBE/\2 && sync""",
        )
        private const val PROBE = Router.PROBE
        private const val KILL_SWITCH_ON = "uci set 'route_policy.@default[0].enabled=0' && " +
            "{ uci -q delete 'network.vpn_to_main' || true; } && uci commit route_policy && uci commit network && " +
            "/etc/init.d/network reload"
        /** How [Router.routeCount] counts a table's routes. */
        private val ROUTE_COUNT = Regex("""ip route show table (\w+) \| wc -l""")
        /** How [Router.defaultRouteDevices] reads the main table's default routes. */
        private const val DEFAULT_ROUTE_DEVICES = "ip route show table main | awk '\$1 == \"default\" { d = \"-\"; " +
            "for (i = 2; i < NF; i++) if (\$i == \"dev\") d = \$(i + 1); print d }'"
        /** How [Router.wifiOn] reads GL's Wi-Fi settings, with the pattern of the lines that grep keeps. */
        private val WIFI_SETTINGS = Regex("""uci -q show wireless \| grep -E '(.*)'\n\[ \$\? -le 1 \]""")
        /** The names and the key of the fake router's Wi-Fi networks, which the debug log must not get. */
        const val WIFI_NAME = "GL-E5800-c3d"
        const val WIFI_GUEST_NAME = "Guest.disabled=0"
        const val WIFI_KEY = "fake-key-2468"
        /** How [Router.interfaceStatus] reads whether an interface is up and its device. */
        private val INTERFACE_STATUS =
            Regex("""s=\$\(ifstatus (\w+)\) \|\| exit 3; echo "\${'$'}s" \| jsonfilter -e '@\.up' -e '@\.l3_device'""")
        /** How [Router.bridge] reads the bridge of the USB-C port's network device. */
        private const val USB_BRIDGE = "l=\$(ip -o link show ecm0) || exit 3; " +
            "echo \"\$l\" | awk '{ for (i = 1; i < NF; i++) if (\$i == \"master\") print \$(i + 1) }'"
        /** How [Router.missingCommands] looks for commands. */
        private val COMMAND_LOOKUP =
            Regex("for c in ([a-z0-9_ ]+); do command -v \\\$c >/dev/null \\|\\| echo \\\$c; done")
        /** How [Router.dnsServers] reads what listens on the DNS servers' ports. */
        private val DNS_SERVERS =
            Regex("""netstat -lnup \| while .* udp\*:53 \| udp\*:2153\) .* \| sort -u""", RegexOption.DOT_MATCHES_ALL)
        /** How [Router.overlay] reads the overlay's line in `/proc/mounts` and its reserve. */
        private val OVERLAY =
            Regex("""# shellcheck .*\nset -- .* /proc/mounts\)\necho .*/reserved_clusters 2>/dev/null\)""")

        /** How [Router.logFollowers] lists the `logread -f` processes. */
        private val LOG_FOLLOWERS = Regex("""for c in /proc/\[0-9]\*/cmdline; .* \| grep -E '\^\[\^ ]\*logread .*""")
        private val MODEM = listOf("gl_modem", "get_result_AT", "set_feature_config", "curl")
        /** How [Router.churnChains] lists the chains of Churn's rules that GL's firewall has. */
        private val CHURN_CHAINS = listOf("churn_sim", "churn_route", "churn_dns")
            .joinToString("; ") { "nft list chain inet fw4 $it >/dev/null 2>&1 && echo $it" }
        private const val FIREWALL_LOADED = "nft list chain inet fw4 churn_sim >/dev/null && " +
            "nft list chain inet fw4 churn_route >/dev/null && nft list chain inet fw4 churn_dns >/dev/null"

        /**
         * The network devices of our Mudi 7, without the tunnel's, as `/sys/class/net` lists them: the SIM's data
         * interfaces are there in airplane mode too.
         */
        private val NETWORK_DEVICES = listOf(
            "br-lan", "ecm0", "eth0", "lo", "rmnet_data0", "rmnet_data1", "rmnet_data15", "rmnet_data16", "rmnet_data2",
            "rmnet_data3", "rmnet_data4", "rmnet_data5", "rmnet_ipa0", "wlan0",
        )

        /** The SIM's data interfaces among them, which `rmnet_data*` matches. */
        private val SIM_INTERFACES = NETWORK_DEVICES.filter { it.startsWith("rmnet_data") }

        /** The bytes of an IP and a UDP header, over IPv4 and over IPv6, which nft counts and WireGuard doesn't. */
        private const val IPV4_UDP_HEADERS = 28
        private const val IPV6_UDP_HEADERS = 48

        /** The bytes of a ping as BusyBox's ping sends it by default, with 56 bytes of data. */
        private const val PING_BYTES = 84

        /** Router's script that picks the numbers out of GL's files, as the removal test sends it. */
        private val NUMBERS_IN_FILES = """
            while IFS= read -r f; do
            	[ -e "${'$'}f" ] || continue
            	tr -cs '0-9' '\n' < "${'$'}f"
            	echo
            done | grep -E '^([0-9]{15}|[0-9]{18,20})${'$'}' | sort -u
        """.trimIndent()

        /** The leak watch's counters as [Router.addLeakCounters] adds them. */
        private val LEAK_COUNTERS = """
            table inet churn_watch
            delete table inet churn_watch
            table inet churn_watch {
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

        /** Chrony's settings as our Mudi 7 listed them, shortened. */
        // cspell:disable
        private val CHRONY = """
            chrony.@pool[0]=pool
            chrony.@pool[0].hostname='time.cloudflare.com'
            chrony.@pool[0].iburst='yes'
            chrony.@pool[0].nts='yes'
            chrony.@dhcp_ntp_server[0]=dhcp_ntp_server
            chrony.@dhcp_ntp_server[0].disabled='no'
            chrony.time_nl=server
            chrony.time_nl.hostname='ntppool1.time.nl'
            chrony.netnod=server
            chrony.netnod.hostname='nts.netnod.se'
            chrony.ptb=server
            chrony.ptb.hostname='ptbtime1.ptb.de'
            chrony.dfm=server
            chrony.dfm.hostname='time.dfm.dk'
            chrony.cifelli=server
            chrony.cifelli.hostname='time.cifelli.xyz'
        """.trimIndent() + "\n"
        // cspell:enable

        /** GL's firewall rule for its eSIM manager's port, with the settings our Mudi 7 listed. */
        val LPA_RULE = """
            firewall.block_lpa_port=rule
            firewall.block_lpa_port.name='Block LPA External Port'
            firewall.block_lpa_port.src='lan'
            firewall.block_lpa_port.dest_port='3456'
            firewall.block_lpa_port.proto='tcp'
            firewall.block_lpa_port.target='DROP'
            firewall.block_lpa_port.enabled='1'
        """.trimIndent() + "\n"

        /** What listens on TCP ports, shortened to SSH's and the eSIM manager's, whose line our Mudi 7 listed. */
        val TCP_PORTS = """
            Active Internet connections (only servers)
            Proto Recv-Q Send-Q Local Address           Foreign Address         State
            tcp        0      0 0.0.0.0:22              0.0.0.0:*               LISTEN
            tcp        0      0 :::3456                 :::*                    LISTEN
        """.trimIndent() + "\n"

        /** The answer recorded on our Mudi 7, shortened. */
        val FEATURE_CONFIG = """
            {
            	"s1_bcpu_p0133_v2c7c": {
            		"network_mode": "AUTO"
            	},
            	"s2_bcpu_p0133_v2c7c": {
            		"network_mode": "AUTO"
            	},
            	"bcpu_p0133_v2c7c": {
            		"failover": {
            			"slot_type": [
            				{
            					"type": 0,
            					"slot": 1
            				},
            				{
            					"type": 0,
            					"slot": 2
            				}
            			],
            			"esim2_enable": false,
            			"current_sim": 1
            		}
            	}
            }
        """.trimIndent()
    }
}
