import 'dart:io';

class NetworkInterfaceInfo {
  final String ifaceName;
  final String ip;
  final String type; // 'wifi' | 'ethernet' | 'lan'

  const NetworkInterfaceInfo(this.ifaceName, this.ip, this.type);
}

/// Returns local IPv4 addresses (excluding loopback), mirroring the Python
/// `netSvc.get_network_ips()` logic: classify by common interface-name hints.
Future<List<NetworkInterfaceInfo>> getNetworkIps() async {
  final result = <NetworkInterfaceInfo>[];
  try {
    final interfaces = await NetworkInterface.list(
      type: InternetAddressType.IPv4,
      includeLoopback: false,
      includeLinkLocal: false,
    );
    for (final iface in interfaces) {
      for (final address in iface.addresses) {
        final ip = address.address;
        if (ip.startsWith('127.') || ip.contains(':')) continue;
        final cleanIp = ip.split('%')[0];
        final type = _classify(iface.name);
        // cellular interfaces are not useful LAN endpoints: skip like Python
        if (iface.name.toLowerCase().contains('rmnet') ||
            iface.name.toLowerCase().contains('ccmni')) {
          continue;
        }
        result.add(NetworkInterfaceInfo(iface.name, cleanIp, type));
      }
    }
  } catch (_) {
    // ignore errors
  }
  return result;
}

String _classify(String name) {
  final lower = name.toLowerCase();
  if (lower.contains('wlan') || lower.contains('wl') || lower.contains('wifi')) {
    return 'wifi';
  }
  if (lower.contains('eth') || lower.contains('en')) return 'ethernet';
  return 'lan';
}
