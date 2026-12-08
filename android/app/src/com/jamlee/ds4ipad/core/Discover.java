package com.jamlee.ds4ipad.core;

/**
 * 扫描局域网找 iPad：本机地址算出 /24 网段，把 HERE 回包翻成「哪台、叫什么」。
 *
 * 只有纯函数和一个收集器，不碰 socket：扫网段那 254 个包在外面发，回来的字符串交进来。
 * 这样「同一台回两次只算一台」「名字空了兜底」「不是 HERE 的包不算」都能脱开手机验证。
 */
public final class Discover {

    private Discover() {
    }

    /** 本机 IPv4 的 /24 前缀；拿不到或不是完整四段时返回 null（界面据此提示先连 Wi-Fi）。 */
    public static String prefix(String localIpv4) {
        if (localIpv4 == null) return null;
        String[] parts = localIpv4.split("\\.", -1);
        /* 少一段多一段都不是本机地址：按最后一段切会切出 192.168. 这种半截网段，扫 254 个空地址 */
        if (parts.length != 4) return null;
        for (String part : parts) {
            if (part.isEmpty() || !part.chars().allMatch(Character::isDigit)) return null;
        }
        return parts[0] + "." + parts[1] + "." + parts[2] + ".";
    }

    /** HERE 回包里的设备名；不是 HERE 的包返回 null（PONG、STATUS 都可能是邻居发来的）。 */
    public static String nameFromReply(String reply) {
        if (reply == null) return null;
        String r = reply.trim();
        if (!r.startsWith("HERE")) return null;
        String name = r.length() > 4 ? r.substring(4).trim() : "";
        return name;
    }

    /** 给人看的名字：没有名字就写 iPad，别把空串摆到对话框里。 */
    public static String label(String name) {
        return name == null || name.length() == 0 ? "iPad" : name;
    }

    /** 扫描结果：同一台回两次只算一台，先到的顺序就是显示顺序。 */
    public static final class Found {

        private final java.util.List<String> ips = new java.util.ArrayList<>();
        private final java.util.Map<String, String> names = new java.util.HashMap<>();

        public void add(String ip, String name) {
            if (ip == null || ip.length() == 0) return;
            if (names.containsKey(ip)) {
                /* 先到的名字留着：后到的可能是同一台换了个说法，不必让选项跳一下 */
                if (names.get(ip).isEmpty() && name != null && !name.isEmpty()) names.put(ip, name);
                return;
            }
            ips.add(ip);
            names.put(ip, name == null ? "" : name);
        }

        public java.util.List<String> ips() {
            return java.util.Collections.unmodifiableList(ips);
        }

        public String nameAt(int i) {
            return label(names.get(ips.get(i)));
        }

        public boolean isEmpty() {
            return ips.isEmpty();
        }
    }
}
