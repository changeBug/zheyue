"""只在临时目录模拟发布边界，绝不连接仓库、触碰手机或修改真实更新清单。"""
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import Mock, patch

api = runpy.run_path(str(Path(__file__).with_name("release.py")))


class ReleaseTests(unittest.TestCase):
    """覆盖版本回退、附件冲突、联网失败和中断重试。"""

    def setUp(self):
        """为每个场景准备内容独立的模拟正式版。"""
        self.info = dict(versionName="0.1.12", versionCode=13, size=3, sha256="a" * 64, notes=["示例"])
        self.apk = Path("Zheyue-0.1.12-arm64.apk")
        self.item = dict(assets=[dict(name=self.apk.name, size=3, digest="sha256:" + "a" * 64, state="uploaded")])

    def test_version(self):
        """版本名和编号都要升级，完全相同的版本只允许恢复。"""
        check = api["validate_version"]
        self.assertTrue(check(self.info, "0.1.13", 14))
        self.assertFalse(check(self.info, "0.1.12", 13))
        for name, code in [("0.1.9", 14), ("0.1.13", 13), ("0.1.12", 14)]:
            with self.assertRaises(RuntimeError):
                check(self.info, name, code)

    def test_mismatch(self):
        """拒绝不完整、签名包摘要不匹配和同名文件大小变化。"""
        check = api["check_asset"]
        check(self.item, self.apk, self.info)
        for change in [dict(state="starter"), dict(size=5), dict(digest="other")]:
            with self.assertRaises(RuntimeError):
                check(dict(assets=[dict(self.item["assets"][0], **change)]), self.apk, self.info)

    def test_reuse(self):
        """公开附件已有相同摘要时仅重新回读，不重新上传或替换。"""
        upload = api["upload"]
        network = Mock()
        calls = Mock()

        def existing(tag):
            """从实际生成的版本说明构造只读发行版响应。"""
            body = (Path(folder) / f"notes-{tag}.md").read_text()
            return dict(self.item, prerelease=False, draft=False, body=body)

        with tempfile.TemporaryDirectory() as folder, patch.dict(upload.__globals__, OUT=Path(folder),
                release_info=existing, run=calls, prepare={"check_public": network}):
            upload("v0.1.12", self.apk, self.info)
            calls.assert_not_called()
            network.assert_called_once()

    def test_abort(self):
        """模拟附件校验失败，手机清单和镜像必须保持原样。"""
        publish = api["publish"]
        manifest = Mock()
        sync = Mock()

        def fake_git(*args):
            """返回已同步的 main 和本地版本提交，不执行真实 Git 命令。"""
            return {"ls-remote": "abcd refs/heads/main", "log": "release: v0.1.12", "tag": ""}.get(args[0], "abcd")

        with patch.dict(publish.__globals__, git=fake_git, run=Mock(return_value="true"),
                verify_input=Mock(), release_build=Mock(return_value=(self.apk, self.info)),
                upload=Mock(side_effect=ValueError("附件不匹配")), publish_manifest=manifest, sync_private=sync):
            with self.assertRaisesRegex(ValueError, "附件不匹配"):
                publish("0.1.12", 13, dict(versionName="0.1.11", versionCode=12), True)
        manifest.assert_not_called()
        sync.assert_not_called()


if __name__ == "__main__":
    unittest.main()
