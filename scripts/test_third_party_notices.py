import json
from pathlib import Path
import unittest

IOS = Path(__file__).resolve().parents[1] / "apps/ios"
RESOLVED = IOS / "Smallnext.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved"
# Package.resolved에는 있지만 앱이 연결한 제품(FirebaseCore, FirebaseCrashlytics, Auth, GRDB)이 iOS에서 쓰지 않는 패키지다.
# 새 패키지는 Package.swift의 target을 따라가 쓰는지 확인한 뒤 여기나 고지 파일에 적는다.
NOT_IN_THE_APP = {
    "abseil-cpp-binary", "app-check", "google-ads-on-device-conversion-ios-sdk", "googleappmeasurement",
    "grpc-binary", "gtm-session-fetcher", "interop-ios-for-google-sdks", "leveldb", "swift-asn1",
}


class ThirdPartyNoticesTests(unittest.TestCase):
    def test_every_ios_package_has_a_notice_or_stays_out_of_the_app(self):
        lines = (IOS / "Resources/ThirdPartyNotices.txt").read_text(encoding="utf-8").lower().splitlines()
        pins = {pin["identity"]: pin["location"].removesuffix(".git").lower()
                for pin in json.loads(RESOLVED.read_text(encoding="utf-8"))["pins"]}
        self.assertEqual({identity for identity, url in pins.items() if url not in lines}, NOT_IN_THE_APP)


if __name__ == "__main__":
    unittest.main()
