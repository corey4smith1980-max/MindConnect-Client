import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_hbb/common.dart';
import 'package:flutter_hbb/models/platform_model.dart';

/// Desktop copy of the Android `MindCoreBrand` coffee list and policy links.
const kMindCoreProductName = 'MindCore-Desk';
const kMindCoreWebsite = 'https://mindcore.network';
const kMindCorePrivacyUrl = 'https://mindcore.network/privacy';
const kMindCoreTermsUrl = 'https://mindcore.network/terms';
const kMindCoreSupportEmail = 'support@mindcore.network';
const kMindCoreDeveloper = 'Corey Smith (IAM)';
const kMindCoreCdapUrl = 'wss://mindcore.network/cdap';
const kMindCorePublicIp = '104.207.90.103';
const kMindCorePublicHost = 'mindcore.network';

class MindCoreWallet {
  const MindCoreWallet(this.symbol, this.name, this.network, this.address);
  final String symbol;
  final String name;
  final String network;
  final String address;
}

/// Same coins and addresses as the Android Buy-me-a-coffee dialog.
const kMindCoreCoffeeWallets = <MindCoreWallet>[
  MindCoreWallet('BTC', 'Bitcoin', 'Bitcoin (BTC)',
      'bc1qj0rsjcek22nuxrjlm8yajp7lm5rl37235yvzxk'),
  MindCoreWallet('USDT', 'Tether USD', 'Tron (TRC-20)',
      'TP5xpj5MQo5NPecyt7Cm9Q6vQAWFCYNrdX'),
  MindCoreWallet('USDT', 'Tether USD', 'Ethereum (ERC-20)',
      '0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0'),
  MindCoreWallet('ETH', 'Ether', 'Ethereum (ERC-20)',
      '0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0'),
  MindCoreWallet('USDC', 'USD Coin', 'Ethereum (ERC-20)',
      '0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0'),
  MindCoreWallet('LTC', 'Litecoin', 'Litecoin (LTC)',
      'ltc1qg0e63gvgxxx0yz3n246ap374ad279rauk0wvqp'),
  MindCoreWallet(
      'XMR',
      'Monero',
      'Monero (XMR)',
      '877ivcbNoQaWJQKYvnLHuaWpybvJzV8iJhHpnsCGjeJpZEX6TcxEspRin7S4K3zaFx1Hfm5Y8c8HBSXNRqvoQ7p6218J5K6'),
  MindCoreWallet('DAI', 'Dai', 'Ethereum (ERC-20)',
      '0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0'),
  MindCoreWallet('FDUSD', 'First Digital USD', 'Ethereum (ERC-20)',
      '0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0'),
  MindCoreWallet('PYUSD', 'PayPal USD', 'Ethereum (ERC-20)',
      '0x12dD49d2e08C83dfE86E0CB87eE467af9F8245C0'),
];

bool mindCoreHostIsPublic(String value) {
  final host = value
      .trim()
      .replaceFirst(RegExp(r'^https?://'), '')
      .split('/')
      .first
      .split(':')
      .first
      .toLowerCase();
  return host == kMindCorePublicIp || host == kMindCorePublicHost;
}

Future<void> showMindCoreCoffeeDialog(BuildContext context) {
  return showDialog<void>(
    context: context,
    builder: (context) {
      return AlertDialog(
        title: const Text('Buy IAM a coffee'),
        content: SizedBox(
          width: 460,
          child: SingleChildScrollView(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'Support $kMindCoreProductName with crypto or a USD stablecoin. Always check the network before sending.',
                  style: Theme.of(context).textTheme.bodyMedium,
                ),
                const SizedBox(height: 12),
                for (final wallet in kMindCoreCoffeeWallets)
                  _WalletRow(wallet: wallet),
              ],
            ),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(),
            child: const Text('Close'),
          ),
        ],
      );
    },
  );
}

class _WalletRow extends StatelessWidget {
  const _WalletRow({required this.wallet});
  final MindCoreWallet wallet;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Container(
      margin: const EdgeInsets.only(bottom: 8),
      padding: const EdgeInsets.fromLTRB(12, 8, 4, 8),
      decoration: BoxDecoration(
        color: theme.colorScheme.onSurface.withOpacity(0.06),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text('${wallet.symbol} • ${wallet.name}',
                    style: theme.textTheme.titleSmall),
                Text(wallet.network, style: theme.textTheme.labelSmall),
                const SizedBox(height: 2),
                SelectableText(
                  wallet.address,
                  style: theme.textTheme.bodySmall
                      ?.copyWith(fontFamily: 'monospace'),
                ),
              ],
            ),
          ),
          IconButton(
            tooltip: 'Copy ${wallet.symbol} address',
            onPressed: () async {
              await Clipboard.setData(ClipboardData(text: wallet.address));
              showToast('${wallet.symbol} address copied');
            },
            icon: const Icon(Icons.copy, size: 18),
          ),
        ],
      ),
    );
  }
}

/// Public server is read-only. LAN replaces it until the switch is turned off.
class MindCoreServerSettings extends StatefulWidget {
  const MindCoreServerSettings({Key? key}) : super(key: key);

  @override
  State<MindCoreServerSettings> createState() => _MindCoreServerSettingsState();
}

class _MindCoreServerSettingsState extends State<MindCoreServerSettings> {
  late final TextEditingController _hostController;
  String _error = '';
  bool _editing = false;

  @override
  void initState() {
    super.initState();
    final current = bind.mainGetOptionSync(key: 'custom-rendezvous-server');
    final lan = mindCoreHostIsPublic(current) ? '' : current.split(':').first;
    _hostController = TextEditingController(text: lan);
  }

  @override
  void dispose() {
    _hostController.dispose();
    super.dispose();
  }

  bool get _lanActive {
    final current = bind.mainGetOptionSync(key: 'custom-rendezvous-server');
    return current.trim().isNotEmpty && !mindCoreHostIsPublic(current);
  }

  Future<void> _usePublic() async {
    await bind.mainSetOption(key: 'custom-rendezvous-server', value: '');
    await bind.mainSetOption(key: 'relay-server', value: '');
    await bind.mainSetOption(key: 'api-server', value: '');
    await bind.mainSetOption(key: 'key', value: '');
    if (!mounted) return;
    setState(() => _error = '');
  }

  Future<void> _useLan() async {
    var host = _hostController.text.trim();
    host = host.replaceFirst(RegExp(r'^https?://'), '').split('/').first;
    if (host.contains(':') && ':'.allMatches(host).length == 1) {
      host = host.split(':').first;
    }
    if (host.isEmpty || host.contains(RegExp(r'\s'))) {
      setState(() => _error = 'Enter a valid IP or hostname');
      return;
    }
    await bind.mainSetOption(key: 'custom-rendezvous-server', value: host);
    await bind.mainSetOption(key: 'relay-server', value: '$host:21117');
    await bind.mainSetOption(key: 'api-server', value: 'http://$host:21121');
    if (!mounted) return;
    setState(() => _error = '');
    showToast('Using LAN server');
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final id = bind.mainGetOptionSync(key: 'custom-rendezvous-server');
    final relay = bind.mainGetOptionSync(key: 'relay-server');
    final api = bind.mainGetOptionSync(key: 'api-server');
    final lan = _lanActive;
    final showLan = lan || _editing;
    final publicLabel = id.contains(kMindCorePublicHost)
        ? 'Public (hostname fallback)'
        : 'Public';
    final idText = id.contains(':') ? id : (id.isEmpty ? '' : '$id:21116');
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(Icons.dns_outlined, size: 20),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      showLan ? 'LAN server' : 'MindCore server',
                      style: const TextStyle(fontSize: 15),
                    ),
                    Text(
                      lan
                          ? 'Using local server ${_hostController.text}. Turn off to return to $kMindCorePublicHost.'
                          : '$publicLabel server is permanent. Turn on LAN to use a server on this network.',
                      style: theme.textTheme.bodySmall,
                    ),
                  ],
                ),
              ),
              Switch(
                value: showLan,
                onChanged: (on) async {
                  if (!on) {
                    _editing = false;
                    await _usePublic();
                  } else {
                    setState(() => _editing = true);
                  }
                },
              ),
            ],
          ),
          const SizedBox(height: 8),
          SelectableText('ID: $idText', style: theme.textTheme.bodySmall),
          SelectableText('Relay: $relay', style: theme.textTheme.bodySmall),
          SelectableText('API: $api', style: theme.textTheme.bodySmall),
          SelectableText('CDAP: $kMindCoreCdapUrl',
              style: theme.textTheme.bodySmall),
          if (showLan) ...[
            const SizedBox(height: 8),
            TextField(
              controller: _hostController,
              decoration: InputDecoration(
                labelText: 'LAN server IP or hostname',
                hintText: '192.168.1.10',
                errorText: _error.isEmpty ? null : _error,
                isDense: true,
              ),
            ),
            const SizedBox(height: 8),
            Align(
              alignment: Alignment.centerRight,
              child: ElevatedButton(
                onPressed: _useLan,
                child: Text(lan ? 'Update LAN server' : 'Use LAN server'),
              ),
            ),
          ],
        ],
      ),
    );
  }
}
