// Basic smoke test for OpenSMS app.

import 'package:flutter_test/flutter_test.dart';

import 'package:flutter_app/open_sms_app.dart';

void main() {
  testWidgets('OpenSmsApp renders', (WidgetTester tester) async {
    await tester.pumpWidget(const OpenSmsApp());
    // The app shows a loading indicator while config initializes.
    expect(find.byType(OpenSmsApp), findsOneWidget);
  });
}
