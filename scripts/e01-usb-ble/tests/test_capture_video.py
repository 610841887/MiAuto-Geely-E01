from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from capture_connection import UNSIGNALED, VIDEO_COLUMNS, capture_video, surface_frames, video_frames, video_rows


class VideoTimingTest(unittest.TestCase):
    def test_align_by_exact_surface_timestamp(self):
        prefix = "11-29 13:57:01.510   123   456 D E01CarLinkFrame: "
        received, submitted = video_frames(prefix + message for message in (
            "receive ns=1000000 gapUs=-1 depth=0",
            "receive ns=20000000 gapUs=19000 depth=4",
            "submit ns=21000000 receiveNs=1000000 outputNs=19000000",
            "submit ns=40000000 receiveNs=20000000 outputNs=35000000",
            "receive ns=50000000 gapUs=30000 depth=2",
        ))
        composed = dict(surface_frames("16666666\n0 0 0\n21000000 25000000 22000000\n"
                                       "40000000 46000000 41000000\n50000000 67000000 50000000\n"))
        first, second, third = (dict(zip(VIDEO_COLUMNS, row))
                                for row in video_rows(received, submitted, composed))
        self.assertEqual(first["present_status"], "matched")
        self.assertEqual(first["receive_to_present_us"], 24000)
        self.assertIsNone(first["receive_gap_us"])
        self.assertEqual(second["receive_gap_us"], 19000)
        self.assertEqual(second["queue_depth"], 4)
        self.assertEqual(second["receive_to_decoder_output_us"], 15000)
        self.assertEqual(second["receive_to_surface_us"], 20000)
        self.assertEqual(second["surface_to_present_us"], 6000)
        self.assertEqual(second["present_gap_us"], 21000)
        self.assertEqual(third["present_status"], "no_surface_submission")

    def test_never_estimate_invalid_or_missing_presentation(self):
        received, submitted = {10_000: (20, 1)}, {10_000: (20_000, 18_000)}
        for snapshots, expected in (
            ({20_001: (30_000, 20_001)}, "no_surfaceflinger_match"),
            ({20_000: (19_999, 20_000)}, "invalid_present_time"),
            ({20_000: (21_000, 22_000)}, "invalid_present_time"),
            ({20_000: (UNSIGNALED, 20_000)}, "present_time_unavailable"),
        ):
            with self.subTest(expected=expected):
                row = dict(zip(VIDEO_COLUMNS, next(video_rows(received, submitted, snapshots))))
                self.assertEqual(row["present_status"], expected)
                self.assertEqual(row["receive_to_surface_us"], 10)
                self.assertIsNone(row["receive_to_present_us"])

    def test_present_gap_requires_valid_adjacent_frames(self):
        surfaces = [100_000, 120_000, 140_000, 160_000]
        received = {surface - 5_000: (20, 1) for surface in surfaces}
        submitted = {surface - 5_000: (surface, surface - 1_000) for surface in surfaces}
        valid = {surface: (surface + 1_000, surface) for surface in surfaces}
        for present in (None, (119_999, 120_000), (UNSIGNALED, 120_000)):
            with self.subTest(present=present):
                composed = valid.copy()
                if present is None:
                    del composed[120_000]
                else:
                    composed[120_000] = present
                rows = [dict(zip(VIDEO_COLUMNS, row)) for row in video_rows(received, submitted, composed)]
                self.assertIsNone(rows[2]["present_gap_us"])
                self.assertEqual(rows[2]["surface_to_present_us"], 1)
                self.assertEqual(rows[3]["present_gap_us"], 20)

        del submitted[115_000]
        rows = [dict(zip(VIDEO_COLUMNS, row)) for row in video_rows(received, submitted, valid)]
        self.assertIsNone(rows[2]["present_gap_us"])

    def test_adb_failure_keeps_rows_and_reads_back_restored_property(self):
        prefix = "11-29 13:57:01.510   123   456 D E01CarLinkFrame: "
        with patch("capture_connection.adb_target", return_value=["adb", "-s", "fixture"]), \
             patch("capture_connection.subprocess.Popen") as launch, \
             patch("capture_connection.subprocess.check_output") as shell, \
             patch("capture_connection.time.sleep"):
            logcat = launch.return_value.__enter__.return_value
            logcat.poll.return_value = None
            logcat.stdout = [
                prefix + "receive ns=10000000 gapUs=-1 depth=2\n",
                prefix + "submit ns=20000000 receiveNs=10000000 outputNs=18000000\n",
            ]
            shell.side_effect = [
                "I", "", "D", "SurfaceView", "16666666\n20000000 27000000 21000000",
                subprocess.CalledProcessError(1, "adb"), "", "D", "", "I",
            ]
            rows, interruption = capture_video("adb", "fixture", 3, lambda: False)
        row = dict(zip(VIDEO_COLUMNS, next(rows)))
        self.assertEqual(row["present_status"], "matched")
        self.assertEqual(row["receive_to_present_us"], 17_000)
        self.assertIsNotNone(interruption)
        self.assertEqual(shell.call_count, 10)
        self.assertIn("setprop log.tag.E01CarLinkFrame I", shell.call_args_list[-2].args[0])
        self.assertIn("getprop log.tag.E01CarLinkFrame", shell.call_args.args[0])


if __name__ == "__main__":
    unittest.main()
