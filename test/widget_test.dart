import 'package:flutter_test/flutter_test.dart';
import 'package:fake_gps/main.dart';

void main() {
  test('preset places exist', () {
    expect(presetPlaces.length, 6);
    expect(presetPlaces.first.name, 'Mohammadpur');
  });
}
