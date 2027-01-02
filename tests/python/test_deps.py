from __future__ import annotations

import io
import zipfile
from pathlib import Path
from unittest.mock import patch

from sdk import deps


def _make_wheel_bytes(files: dict[str, bytes]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        for name, content in files.items():
            zf.writestr(name, content)
    return buf.getvalue()


def test_install_pure_python_wheel(tmp_path: Path) -> None:
    wheel_bytes = _make_wheel_bytes({"demo_pkg/__init__.py": b"VALUE = 42\n"})
    fake_meta = {
        "urls": [
            {
                "packagetype": "bdist_wheel",
                "filename": "demo_pkg-1.0.0-py3-none-any.whl",
                "url": "https://files.pythonhosted.org/packages/demo_pkg-1.0.0-py3-none-any.whl",
            }
        ]
    }
    with (
        patch.object(deps, "_fetch_json", return_value=fake_meta),
        patch.object(deps, "_fetch_bytes", return_value=wheel_bytes),
    ):
        res = deps.install_reqs(["demo_pkg==1.0.0"], packages_dir=str(tmp_path))

    assert res["ok"] is True
    assert res["installed"] == ["demo_pkg-1.0.0-py3-none-any.whl"]
    assert res["errors"] == []
    assert (tmp_path / "demo_pkg" / "__init__.py").read_text() == "VALUE = 42\n"


def test_rejects_native_only_wheel(tmp_path: Path) -> None:
    fake_meta = {
        "urls": [
            {
                "packagetype": "bdist_wheel",
                "filename": "numpy-2.0.0-cp313-cp313-manylinux_2_17_x86_64.whl",
                "url": "https://files.pythonhosted.org/packages/numpy.whl",
            }
        ]
    }
    with patch.object(deps, "_fetch_json", return_value=fake_meta):
        res = deps.install_reqs(["numpy"], packages_dir=str(tmp_path))

    assert res["ok"] is False
    assert res["installed"] == []
    assert "Gradle chaquopy.pip{}" in res["errors"][0]
    assert "Termux" in res["errors"][0]


def test_blocks_zip_slip_wheel(tmp_path: Path) -> None:
    bad_wheel = _make_wheel_bytes({"../escape.py": b"bad = True\n"})
    fake_meta = {
        "urls": [
            {
                "packagetype": "bdist_wheel",
                "filename": "evil-1.0.0-py3-none-any.whl",
                "url": "https://files.pythonhosted.org/packages/evil-1.0.0-py3-none-any.whl",
            }
        ]
    }
    dest = tmp_path / "packages"
    with (
        patch.object(deps, "_fetch_json", return_value=fake_meta),
        patch.object(deps, "_fetch_bytes", return_value=bad_wheel),
    ):
        res = deps.install_reqs(["evil"], packages_dir=str(dest))

    assert res["ok"] is False
    assert not (tmp_path / "escape.py").exists()
    assert "unsafe archive path" in res["errors"][0]


def test_rejects_invalid_requirement_syntax(tmp_path: Path) -> None:
    res = deps.install_reqs(["pkg~=1.0"], packages_dir=str(tmp_path))
    assert res["ok"] is False
    assert "Unsupported requirement syntax" in res["errors"][0]


def test_install_gte_and_transitive_deps(tmp_path: Path) -> None:
    parent_wheel = _make_wheel_bytes({"requests_mock/__init__.py": b"OK = 1\n"})
    child_wheel = _make_wheel_bytes({"urllib_mock/__init__.py": b"OK = 2\n"})

    meta_map = {
        "https://pypi.org/pypi/requests-mock/json": {
            "info": {
                "version": "2.32.0",
                "requires_dist": [
                    "urllib-mock>=1.0",
                    "win-only>=1.0; sys_platform == 'win32'",
                    "opt-extra>=1.0; extra == 'socks'",
                ],
            },
            "urls": [
                {
                    "packagetype": "bdist_wheel",
                    "filename": "requests_mock-2.32.0-py3-none-any.whl",
                    "url": "https://files.pythonhosted.org/packages/requests_mock-2.32.0-py3-none-any.whl",
                }
            ],
        },
        "https://pypi.org/pypi/urllib-mock/json": {
            "info": {"version": "1.2.0", "requires_dist": []},
            "urls": [
                {
                    "packagetype": "bdist_wheel",
                    "filename": "urllib_mock-1.2.0-py3-none-any.whl",
                    "url": "https://files.pythonhosted.org/packages/urllib_mock-1.2.0-py3-none-any.whl",
                }
            ],
        },
    }
    bytes_map = {
        "https://files.pythonhosted.org/packages/requests_mock-2.32.0-py3-none-any.whl": parent_wheel,
        "https://files.pythonhosted.org/packages/urllib_mock-1.2.0-py3-none-any.whl": child_wheel,
    }

    with (
        patch.object(deps, "_fetch_json", side_effect=lambda url, _t: meta_map[url]),
        patch.object(deps, "_fetch_bytes", side_effect=lambda url, _m, _t: bytes_map[url]),
    ):
        res = deps.install_reqs(["requests-mock>=2.31"], packages_dir=str(tmp_path))

    assert res["ok"] is True
    assert res["installed"] == [
        "requests_mock-2.32.0-py3-none-any.whl",
        "urllib_mock-1.2.0-py3-none-any.whl",
    ]
    assert (tmp_path / "requests_mock" / "__init__.py").is_file()
    assert (tmp_path / "urllib_mock" / "__init__.py").is_file()
