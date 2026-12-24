package org.lazy.oss.util;

import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * 首次初始化数据根时自动探测本机可访问的局域网 IPv4 地址。
 *
 * <p>探测顺序：</p>
 * <ol>
 *   <li>UDP connect 一个外部地址（不会真正发包），取默认路由出口网卡的本机地址；</li>
 *   <li>回退遍历处于启用状态的网卡，选择站点本地（私有）IPv4，跳过回环、169.254.x、常见虚拟网桥；</li>
 *   <li>都拿不到时回退 {@code localhost}。</li>
 * </ol>
 */
public final class NetworkUtils {

    private static final String PROBE_ADDRESS = "8.8.8.8";
    private static final int PROBE_PORT = 53;
    private static final String FALLBACK_HOST = "localhost";
    private static final List<String> VIRTUAL_PREFIXES = List.of(
            "docker", "veth", "br-", "virbr", "vmnet", "vboxnet", "utun", "tun", "tap", "wg", "zt");

    private NetworkUtils() {
    }

    /** 返回探测到的本机 IPv4；没有可用地址时返回 {@code localhost}。 */
    public static String detectLanIpv4() {
        String outbound = outboundIpv4();
        if (outbound != null) {
            return outbound;
        }
        String scanned = scanIpv4();
        return scanned == null ? FALLBACK_HOST : scanned;
    }

    private static String outboundIpv4() {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(InetAddress.getByName(PROBE_ADDRESS), PROBE_PORT);
            return usableIpv4(socket.getLocalAddress());
        } catch (Exception e) {
            return null;
        }
    }

    private static String scanIpv4() {
        try {
            List<Candidate> candidates = new ArrayList<>();
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                try {
                    if (!nif.isUp() || nif.isLoopback() || nif.isPointToPoint()) {
                        continue;
                    }
                } catch (Exception ignored) {
                    continue;
                }
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
                if (isVirtualName(name)) {
                    continue;
                }
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    String ip = usableIpv4(address);
                    if (ip != null) {
                        candidates.add(new Candidate(ip, address.isSiteLocalAddress(), nif.getIndex(), name));
                    }
                }
            }
            candidates.sort(Comparator.comparing((Candidate c) -> !c.siteLocal())
                    .thenComparingInt(Candidate::index)
                    .thenComparing(Candidate::name));
            return candidates.isEmpty() ? null : candidates.get(0).ip();
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isVirtualName(String name) {
        for (String prefix : VIRTUAL_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static String usableIpv4(InetAddress address) {
        if (!(address instanceof Inet4Address)) {
            return null;
        }
        if (address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isAnyLocalAddress() || address.isMulticastAddress()) {
            return null;
        }
        return address.getHostAddress();
    }

    private record Candidate(String ip, boolean siteLocal, int index, String name) {
    }
}
