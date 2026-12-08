package com.jamlee.adbkeep;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * The two observations the app is allowed to make. Nothing here needs a permission the phone does
 * not hand to plain apps: reading a property is just running {@code getprop}, and a connect to
 * 127.0.0.1 is a socket like any other.
 */
final class AdbProbe {

    private AdbProbe() {
    }

    /** Value of a system property, or "" when the read failed. */
    static String getprop(String name) {
        try {
            Process p = new ProcessBuilder("getprop", name).redirectErrorStream(true).start();
            String out = drain(p.getInputStream());
            p.waitFor();
            return out.trim();
        } catch (IOException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    /** True when something accepts a TCP connection on the port. */
    static boolean portOpen(int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), timeoutMs);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String drain(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[512];
        int n;
        while ((n = in.read(chunk)) > 0) {
            buf.write(chunk, 0, n);
        }
        return buf.toString("UTF-8");
    }
}