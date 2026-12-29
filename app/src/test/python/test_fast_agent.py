"""Tests for fast direct actions (act.req), --fast, --state, swipe, key, batch, and requ close-ad."""
import os
import shutil
import subprocess
import tempfile
import threading
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
BIN = os.path.join(HERE, '../../main/assets/setup/bin')
SHOT = os.path.join(BIN, 'shot')
SWIPE = os.path.join(BIN, 'swipe')
KEY = os.path.join(BIN, 'key')
REQU = os.path.join(BIN, 'requ')

SAMPLE_XML = """<?xml version='1.0' encoding='UTF-8'?>
<displays><display id="9"><window>
  <node class="android.widget.TextView" package="com.requapp.requ" text="Games" bounds="[100,2200][300,2320]" clickable="true"/>
  <node class="android.widget.ImageButton" package="com.ad.sdk" resource-id="com.ad.sdk:id/btn_close" content-desc="" clickable="true" bounds="[960,60][1050,150]"/>
  <node class="android.widget.Button" package="com.requapp.requ" resource-id="com.requapp.requ:id/play_btn" text="Play" clickable="true" bounds="[400,1000][680,1120]"/>
</window></display></displays>
""".encode('utf-8')


class FastAgentTest(unittest.TestCase):
    def setUp(self):
        self.host = tempfile.mkdtemp()
        self.vd = os.path.join(self.host, 'data/local/tmp/droid/vd/9')
        os.makedirs(self.vd)
        self.actions = []
        self.text_reqs = []
        self.shot_reqs = []
        self.stop = threading.Event()
        self.thread = threading.Thread(target=self.serve, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.stop.set()
        self.thread.join()
        shutil.rmtree(self.host)

    def serve(self):
        while not self.stop.wait(0.005):
            act = os.path.join(self.vd, 'act.req')
            if os.path.exists(act):
                with open(act, encoding='utf-8') as f:
                    req = f.read().strip()
                os.unlink(act)
                self.actions.append(req)
                reply = 'com.requapp.requ/.MainActivity' if req == 'top' else 'ok'
                with open(os.path.join(self.vd, 'act.done'), 'w', encoding='utf-8') as f:
                    f.write(reply + '\n')

            text_req = os.path.join(self.vd, 'text.req')
            if os.path.exists(text_req):
                with open(text_req, encoding='utf-8') as f:
                    self.text_reqs.append(f.read().strip())
                os.unlink(text_req)
                with open(os.path.join(self.vd, 'ui.xml'), 'wb') as f:
                    f.write(SAMPLE_XML)
                with open(os.path.join(self.vd, 'text.done'), 'w') as f:
                    f.write('')

            shot_req = os.path.join(self.vd, 'shot.req')
            if os.path.exists(shot_req):
                with open(shot_req, encoding='utf-8') as f:
                    self.shot_reqs.append(f.read().strip())
                os.unlink(shot_req)
                with open(os.path.join(self.vd, 'shot.png'), 'wb') as f:
                    f.write(b'\x89PNG fast')
                with open(os.path.join(self.vd, 'shot.done'), 'w') as f:
                    f.write('')

    def run_cmd(self, script, *args, stdin=None):
        env = {'PATH': BIN + ':/usr/bin:/bin', 'DROID_HOST': self.host, 'AGENT_DISPLAY': '9'}
        r = subprocess.run(['sh', script, *args], env=env, capture_output=True, text=True, timeout=10, input=stdin)
        return r.returncode, (r.stdout + r.stderr).strip()

    def test_fast_tap_uses_act_req(self):
        code, out = self.run_cmd(SHOT, '--tap', '540', '1200')
        self.assertEqual((code, out), (0, 'tapped 540,1200'))
        self.assertEqual(self.actions, ['tap 540 1200 0'])

    def test_fast_swipe_and_key_and_top(self):
        self.assertEqual(self.run_cmd(SWIPE, '500', '1500', '500', '400', '300')[0], 0)
        self.assertEqual(self.run_cmd(KEY, '4')[0], 0)
        code, out = self.run_cmd(SHOT, '--top')
        self.assertEqual((code, out), (0, 'com.requapp.requ/.MainActivity'))
        self.assertEqual(self.actions, ['swipe 500 1500 500 400 300', 'key 4', 'top'])

    def test_batch_actions_in_single_request(self):
        code, out = self.run_cmd(SHOT, '--batch', stdin='tap 10 20\nwait 50\nkey 4')
        self.assertEqual(code, 0, out)
        self.assertEqual(self.actions, ['tap 10 20\nwait 50\nkey 4'])

    def test_fast_shot_sends_fast_marker(self):
        code, out = self.run_cmd(SHOT, '--fast')
        self.assertEqual((code, out), (0, '/tmp/shot-9.png'))
        self.assertEqual(self.shot_reqs, ['fast'])
        os.unlink('/tmp/shot-9.png')

    def test_state_includes_top_pkgs_clickable_and_id(self):
        code, out = self.run_cmd(SHOT, '--state')
        self.assertEqual(code, 0, out)
        self.assertIn('TOP: com.requapp.requ/.MainActivity', out)
        self.assertIn('PKGS: com.ad.sdk, com.requapp.requ', out)
        self.assertIn('Play  @540,1060  [clickable]  id=play_btn', out)
        self.assertIn('#btn_close  @1005,105  [clickable]', out)
        self.assertEqual(self.text_reqs, ['fast'])

    def test_requ_close_ad_detects_close_resource_id(self):
        code, out = self.run_cmd(REQU, 'close-ad')
        self.assertEqual(code, 0, out)
        self.assertIn('dismissed ad/popup: #btn_close @1005,105', out)
        self.assertIn('tap 1005 105 0', self.actions)


if __name__ == '__main__':
    unittest.main()
