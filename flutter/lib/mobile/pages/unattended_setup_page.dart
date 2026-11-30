import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_hbb/common.dart';
import 'package:flutter_hbb/consts.dart';
import 'package:flutter_hbb/models/platform_model.dart';

const kUnattendedSetupDone = 'unattended-setup-done';

/// One-time grants for a stock Android host.
///
/// This cannot remove the foreground notification, skip the MediaProjection
/// consent, or stop the user from force-stopping the app. Those need Device
/// Owner, MDM, or root.
class UnattendedSetupPage extends StatefulWidget {
  const UnattendedSetupPage({Key? key}) : super(key: key);

  @override
  State<UnattendedSetupPage> createState() => _UnattendedSetupPageState();
}

class _UnattendedSetupPageState extends State<UnattendedSetupPage> {
  var _step = 0;
  var _oemChecked = false;
  var _busy = false;

  Future<void> _finish() async {
    setState(() => _busy = true);
    await bind.mainSetLocalOption(key: kUnattendedSetupDone, value: 'Y');
    await gFFI.invokeMethod(AndroidChannel.kSetStartOnBootOpt, true);
    if (!gFFI.serverModel.isStart) {
      await gFFI.serverModel.startService();
    }
    if (mounted) Navigator.of(context).pop(true);
  }

  @override
  Widget build(BuildContext context) {
    final pages = [
      _note(
        'MindConnect host setup',
        'This phone will stay available for remote support. Stock Android still shows a silent notification while the host runs. Screen capture needs a system consent, including again after reboot. The app can still be force-stopped.',
        null,
      ),
      _grant(
        'Accessibility',
        'Open system settings and turn on MindConnect Input. The system list shows it as RustDesk Input.',
        () => AndroidPermissionManager.startAction(kActionAccessibilitySettings),
      ),
      _grant(
        'Battery',
        'Allow MindConnect to ignore battery optimizations so the host is less likely to be stopped.',
        () => AndroidPermissionManager.request(kRequestIgnoreBatteryOptimizations),
      ),
      _grant(
        'Display over other apps',
        'Allow the overlay permission. The floating bubble stays off unless you turn it on in Settings.',
        () => AndroidPermissionManager.request(kSystemAlertWindow),
      ),
      if (Platform.isAndroid)
        _grant(
          'Notifications',
          'On Android 13 and newer, allow notifications. The host notification stays silent. Android does not allow removing it.',
          () => AndroidPermissionManager.request(kAndroid13Notification),
        ),
      _note(
        'Start on boot and phone maker settings',
        'Start on boot is turned on when you finish, and Android then asks for screen-capture permission. That consent cannot be skipped on a normal phone, and it is needed again after reboot. Xiaomi, Samsung, Huawei, Oppo, and similar phones also have a separate Autostart setting. Allow MindConnect there, or the host will not come back after reboot.',
        CheckboxListTile(
          value: _oemChecked,
          onChanged: (v) => setState(() => _oemChecked = v == true),
          title: const Text('I checked the phone maker autostart setting'),
          controlAffinity: ListTileControlAffinity.leading,
        ),
      ),
    ];
    final last = _step >= pages.length - 1;
    final canNext = !last || _oemChecked;
    return Scaffold(
      appBar: AppBar(
        automaticallyImplyLeading: false,
        title: Text('Setup ${_step + 1} of ${pages.length}'),
      ),
      body: Padding(
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Expanded(child: pages[_step]),
            Row(
              children: [
                if (_step > 0)
                  TextButton(
                    onPressed: _busy ? null : () => setState(() => _step -= 1),
                    child: const Text('Back'),
                  ),
                const Spacer(),
                ElevatedButton(
                  onPressed: !_busy && canNext
                      ? () {
                          if (last) {
                            _finish();
                          } else {
                            setState(() => _step += 1);
                          }
                        }
                      : null,
                  child: Text(last ? 'Finish and start' : 'Next'),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  Widget _note(String title, String body, Widget? extra) {
    return ListView(
      children: [
        Text(title, style: Theme.of(context).textTheme.titleLarge),
        const SizedBox(height: 12),
        Text(body),
        if (extra != null) extra,
      ],
    );
  }

  Widget _grant(String title, String body, void Function() open) {
    return ListView(
      children: [
        Text(title, style: Theme.of(context).textTheme.titleLarge),
        const SizedBox(height: 12),
        Text(body),
        const SizedBox(height: 16),
        OutlinedButton(onPressed: open, child: Text('Open $title')),
      ],
    );
  }
}
