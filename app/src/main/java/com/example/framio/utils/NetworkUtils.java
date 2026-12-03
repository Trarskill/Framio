package com.example.framio.utils;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.Log;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Network address discovery for local Wi-Fi and USB-tether networks. */
public final class NetworkUtils {

    private static final String TAG = "NetworkUtils";
    public static final int DEFAULT_PORT = 8080;

    private NetworkUtils() { }

    public static final class NetworkAddress {
        private final String interfaceName;
        private final String hostAddress;

        public NetworkAddress(String interfaceName, String hostAddress) {
            this.interfaceName = interfaceName;
            this.hostAddress = hostAddress;
        }

        public String getInterfaceName() { return interfaceName; }
        public String getHostAddress() { return hostAddress; }

        @Override
        public String toString() { return interfaceName + " — " + hostAddress; }
    }

    public static String getWifiIpv4Address(Context context) {
        ConnectivityManager manager =
                (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager != null) {
            try {
                for (Network network : manager.getAllNetworks()) {
                    NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
                    if (capabilities == null || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                    String address = getIpv4Address(manager.getLinkProperties(network));
                    if (address != null) return address;
                }
            } catch (SecurityException e) {
                Log.w(TAG, "Unable to inspect Wi-Fi network properties", e);
            }
        }
        for (NetworkAddress address : getActiveIpv4Addresses()) {
            String name = address.getInterfaceName().toLowerCase(Locale.US);
            if (name.startsWith("wlan") || name.contains("wifi")) return address.getHostAddress();
        }
        return null;
    }

    public static String getWifiServerUrl(Context context, int port) {
        return formatUrl(getWifiIpv4Address(context), port);
    }

    /** Returns active IPv4 interfaces likely to be created by USB tethering. */
    public static List<NetworkAddress> getUsbCandidates(Context context) {
        List<NetworkAddress> all = getActiveIpv4Addresses();
        List<NetworkAddress> namedUsb = new ArrayList<>();
        List<NetworkAddress> otherLocal = new ArrayList<>();
        String wifiAddress = getWifiIpv4Address(context);
        for (NetworkAddress address : all) {
            String name = address.getInterfaceName().toLowerCase(Locale.US);
            if (address.getHostAddress().equals(wifiAddress) || isExcludedInterface(name)) continue;
            if (isLikelyUsbInterface(name)) namedUsb.add(address);
            else if (isPrivateIpv4(address.getHostAddress())) otherLocal.add(address);
        }
        return sortAddresses(namedUsb.isEmpty() ? otherLocal : namedUsb);
    }

    public static String formatUrl(String ipAddress, int port) {
        return ipAddress == null ? null : "http://" + ipAddress + ":" + port;
    }

    public static boolean isAddressActive(String hostAddress) {
        if (hostAddress == null) return false;
        for (NetworkAddress address : getActiveIpv4Addresses()) {
            if (hostAddress.equals(address.getHostAddress())) return true;
        }
        return false;
    }

    private static String getIpv4Address(LinkProperties properties) {
        if (properties == null) return null;
        for (LinkAddress linkAddress : properties.getLinkAddresses()) {
            InetAddress address = linkAddress.getAddress();
            if (address instanceof Inet4Address && !address.isLoopbackAddress()) return address.getHostAddress();
        }
        return null;
    }

    private static List<NetworkAddress> getActiveIpv4Addresses() {
        List<NetworkAddress> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!networkInterface.isUp() || networkInterface.isLoopback()) continue;
                for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress()
                            || address.isLinkLocalAddress()) continue;
                    String hostAddress = address.getHostAddress();
                    if (seen.add(networkInterface.getName() + "\n" + hostAddress)) {
                        result.add(new NetworkAddress(networkInterface.getName(), hostAddress));
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error getting active IPv4 interfaces", e);
        }
        return result;
    }

    private static List<NetworkAddress> sortAddresses(List<NetworkAddress> addresses) {
        addresses.sort(Comparator.comparing(NetworkAddress::getInterfaceName)
                .thenComparing(NetworkAddress::getHostAddress));
        return addresses;
    }

    private static boolean isLikelyUsbInterface(String name) {
        return name.contains("rndis") || name.startsWith("usb") || name.contains("ncm");
    }

    private static boolean isExcludedInterface(String name) {
        return name.startsWith("wlan") || name.contains("wifi") || name.startsWith("rmnet")
                || name.startsWith("ccmni") || name.startsWith("wwan") || name.startsWith("pdp")
                || name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("lo");
    }

    private static boolean isPrivateIpv4(String address) {
        try {
            byte[] bytes = InetAddress.getByName(address).getAddress();
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            return first == 10 || (first == 172 && second >= 16 && second <= 31)
                    || (first == 192 && second == 168);
        } catch (Exception e) {
            return false;
        }
    }
}
