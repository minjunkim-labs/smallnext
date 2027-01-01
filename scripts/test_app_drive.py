"""Pin the pure parts of app_drive: flag checks, label lookup and typing."""
import unittest

import app_drive

DUMP = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
  <node text="목표 정리" content-desc="" clickable="true" bounds="[100,200][300,260]" />
  <node text="" content-desc="목표 목록" clickable="true" bounds="[0,0][50,50]" />
  <node text="목표를 한 문장으로 적어 주세요." content-desc="" clickable="false" bounds="[0,60][400,120]" />
  <node text="" content-desc="" clickable="true" bounds="[0,0][1,1]" />
</hierarchy>"""


class AppDriveTests(unittest.TestCase):
    def test_nodes_skip_unlabelled_and_give_the_centre(self):
        found = app_drive.nodes(DUMP)
        self.assertEqual([n["label"] for n in found], ["목표 정리", "목표 목록", "목표를 한 문장으로 적어 주세요."])
        self.assertEqual(found[0]["centre"], (200, 230))

    def test_find_prefers_exact_then_unique_substring(self):
        found = app_drive.nodes(DUMP)
        self.assertEqual(app_drive.find(found, "목표 정리")["centre"], (200, 230))
        self.assertEqual(app_drive.find(found, "한 문장")["label"], "목표를 한 문장으로 적어 주세요.")

    def test_find_rejects_missing_and_ambiguous_labels(self):
        found = app_drive.nodes(DUMP)
        with self.assertRaisesRegex(ValueError, "No node"):
            app_drive.find(found, "없는 버튼")
        with self.assertRaisesRegex(ValueError, "matches 2"):
            app_drive.find(found, "목표 ")

    def test_launch_turns_flags_on_and_rejects_unknown_keys(self):
        self.assertEqual(app_drive.android_launch_command(["android_core_flow"], ["android_server_ai"])[-6:],
                         ["--ez", "android_core_flow", "true", "--ez", "android_server_ai", "false"])
        self.assertEqual(app_drive.ios_launch_command(["ios_core_flow"], ["user_server_ai"])[-4:],
                         ["-ios_core_flow", "YES", "-user_server_ai", "NO"])
        with self.assertRaisesRegex(ValueError, "Unknown flag"):
            app_drive.android_launch_command(["android_core_flw"])

    def test_type_escapes_spaces_and_refuses_non_ascii(self):
        self.assertEqual(app_drive.android_type_args("write a report")[-1], "write%sa%sreport")
        for text in ("보고서", "a\nb"):
            with self.assertRaisesRegex(ValueError, "printable ASCII"):
                app_drive.android_type_args(text)

    def test_scroll_swipes_the_middle_line_and_rejects_other_directions(self):
        self.assertEqual(app_drive.android_scroll_args("down", 320, 640)[4:8], ["160", "384", "160", "128"])
        self.assertEqual(app_drive.android_scroll_args("up", 320, 640)[4:8], ["160", "128", "160", "384"])
        with self.assertRaisesRegex(ValueError, "up' or 'down"):
            app_drive.android_scroll_args("left", 320, 640)


if __name__ == "__main__":
    unittest.main()
