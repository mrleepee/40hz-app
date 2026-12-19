"""Headless structural smoke tests. Never opens an Android activity."""
from pathlib import Path
from xml.etree import ElementTree
import re, unittest

root = Path(__file__).resolve().parents[1]
code = root / 'app/src/main/java/dev/fortyhz'
main = (code/'MainActivity.kt').read_text()
light = (code/'LightActivity.kt').read_text()

class LightWiring(unittest.TestCase):
    def test_launch_component_exports(self):
        manifest = ElementTree.parse(root/'app/src/main/AndroidManifest.xml')
        ns = '{http://schemas.android.com/apk/res/android}'
        exported = [e.get(ns+'name') for e in manifest.findall('application/*') if e.get(ns+'exported') == 'true']
        self.assertEqual(['.MainActivity'], exported)

    def test_launcher_does_not_read_external_controls(self):
        self.assertNotRegex(main, r'\b(?:getIntent|onNewIntent)\s*\(|\bintent\s*\.|\bintent\s*\?\.')
        self.assertNotRegex(main, r'\bget[A-Za-z]*Extra\(')

    def test_both_entries_require_consent(self):
        self.assertIn('withConsent(includeLight, ::showWarning)', main)
        self.assertIn('withConsent(true, ::showWarning)', main)
        self.assertEqual(3, main.count('openLightScreen()'))  # declaration + two gated calls
        self.assertIn('check(R_GENTLE)', main)

    def test_brightness_wiring(self):
        self.assertIn('EXTRA_MAX_BRIGHTNESS, maxBright.isChecked', main)
        self.assertEqual(1,len(re.findall(r'\.screenBrightness\s*=', light)))
        self.assertIn('SessionSafety.brightness(intent.getBooleanExtra(EXTRA_MAX_BRIGHTNESS, false))', light)

    def test_stop_outside_overlay(self):
        overlay = light.split('overlay = LinearLayout(this)',1)[1].split('val root =',1)[0]
        self.assertNotIn('addView(stop', overlay)
        self.assertRegex(light, r'val column = LinearLayout[\s\S]+?addView\(stop,')
        self.assertIn('choreographer.removeVsyncCallback(vsync)', light)
        self.assertIn('yantra.visibility = android.view.View.INVISIBLE', light)
        self.assertIn('if (stopGate.stopped) return',light)

if __name__ == '__main__':
    unittest.main()
