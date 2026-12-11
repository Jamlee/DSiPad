package com.jamlee.ds4ipad.core;

/**
 * Generated, do not edit by hand.
 * Source: protocol.json    Generator: test/gen_proto.py
 * The gate regenerates and compares, so an edit here is rejected.
 */
public final class Proto {

    /** Android -> iPad data port: dsipadd receives frames here, and the app's PadBus also binds it to answer probes and take FORGET */
    public static final int PORT_DATA = 9000;
    /** rdmfi frame input for RetroArch, and where dsipadd pushes RTT (local loopback) */
    public static final int PORT_RDMFI = 9003;
    /** rdmfi frame input for PPSSPP, its own loopback port so a stuck background app cannot hold the only input port */
    public static final int PORT_RDMFI_PSP = 9004;
    /** dsipadd's mirror into the DsiPad app; theme changes from Android come in here too */
    public static final int PORT_APP = 9009;

    /** The pad's real name, low rate: the phone repeats it every 5 s and the iPad labels the card with it */
    public static final String TOK_NAME = "NAME ";
    /** Stable device id, right after NAME: the iPad uses it to tell 'the same pad' from a new one */
    public static final String TOK_ID = "ID ";
    /** Port changed: the iPad moves the card to the new slot instead of rebuilding it */
    public static final String TOK_MOVED = "MOVED ";
    /** The phone dropped the record: the iPad throws the card away */
    public static final String TOK_FORGET = "FORGET ";
    /** Per-port probe, sent by the iPad every 0.5 s */
    public static final String TOK_PING = "PING ";
    /** The trailing space is required: dsipadd reads it with sscanf("PONG %d") and requires back == the port number */
    public static final String TOK_PONG = "PONG ";
    /** Old probe without a port number: only asks whether anything is listening */
    public static final String TOK_STATUS = "STATUS";
    /** Either end pushes the current skin to the other */
    public static final String TOK_THEME = "THEME ";
    /** A whole combo frame table in one packet */
    public static final String TOK_MTRIG = "MTRIG ";
    /** Android asks the iPad to bring an app to the front; the daemon handles it and does not forward it */
    public static final String TOK_OPEN = "OPEN ";
    /** Android mirrors the chosen MODE-key target (retroarch / ppsspp) to the iPad app; the card hint and guide label follow it */
    public static final String TOK_TARGET = "TARGET ";
    /** Android reports a MODE (PS/XBOX) key edge. The daemon decides: if a target app is in front, return to the DsiPad board; otherwise mirror the MODE to the app so the chooser toggles */
    public static final String TOK_MODE = "MODE";
    /** Android releases a slot: the iPad disconnects and deletes that fake pad. After moving to another P the old slot leaves through this, otherwise a ghost pad stays behind */
    public static final String TOK_GONE = "GONE ";
    /** Android asks for the current skin when it returns to the foreground; the iPad answers THEME <key>. Catches both ends up when the skin changed while the phone was in the background */
    public static final String TOK_THEMEQ = "THEME?";
    /** Android checks in every 5 s: after an iPad restart the device table is empty, and without a check-in it has no address to send THEME to */
    public static final String TOK_HELLO = "HELLO ";
    /** Injected rdmfi tweak reports its loopback frame port is listening; the daemon marks that target alive and forwards frames only while its heartbeat stays fresh */
    public static final String TOK_RDMFI_UP = "UP ";

    private Proto() { }
}
