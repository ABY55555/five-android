import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_inappwebview/flutter_inappwebview.dart';
import 'package:permission_handler/permission_handler.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
  runApp(const FiveApp());
}

class FiveApp extends StatelessWidget {
  const FiveApp({super.key});

  @override
  Widget build(BuildContext context) {
    return const MaterialApp(
      title: 'FIVE',
      debugShowCheckedModeBanner: false,
      home: FiveWebShell(),
    );
  }
}

class FiveWebShell extends StatefulWidget {
  const FiveWebShell({super.key});

  @override
  State<FiveWebShell> createState() => _FiveWebShellState();
}

class _FiveWebShellState extends State<FiveWebShell> {
  static const String _fiveUrl = 'https://project-five.ai.studio';
  static const MethodChannel _native = MethodChannel('com.aby.five/native');

  @override
  void initState() {
    super.initState();
    _requestPermissions();
  }

  Future<void> _requestPermissions() async {
    await [Permission.microphone, Permission.camera].request();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: const Color(0xFF030508),
      body: SafeArea(
        child: InAppWebView(
          initialUrlRequest: URLRequest(url: WebUri(_fiveUrl)),
          initialSettings: InAppWebViewSettings(
            javaScriptEnabled: true,
            mediaPlaybackRequiresUserGesture: false,
            allowsInlineMediaPlayback: true,
            useHybridComposition: true,
          ),
          onWebViewCreated: (controller) {
            controller.addJavaScriptHandler(
              handlerName: 'fiveNative',
              callback: (args) async {
                if (args.isEmpty) return {'ok': false, 'message': 'No action'};
                final String action = args[0].toString();
                final Map<String, dynamic> payload =
                    args.length > 1 && args[1] is Map
                        ? Map<String, dynamic>.from(args[1] as Map)
                        : {};
                try {
                  return await _native.invokeMethod(action, payload);
                } catch (e) {
                  return {'ok': false, 'message': e.toString()};
                }
              },
            );
          },
          onPermissionRequest: (controller, request) async {
            return PermissionResponse(
              resources: request.resources,
              action: PermissionResponseAction.GRANT,
            );
          },
        ),
      ),
    );
  }
}
