# -*- mode: python ; coding: utf-8 -*-


from PyInstaller.utils.hooks import collect_data_files
from PyInstaller.utils.hooks.qt import pyside6_library_info

a = Analysis(
    ['run_window.py'],
    pathex=[],
    binaries=pyside6_library_info.collect_plugins("assetimporters"),
    datas=collect_data_files("winrt", includes=["**/*.pywinrt"]) + [
        ("../design/assets", "design/assets"),
        ("xm5_desktop/Stage.qml", "xm5_desktop"),
        ("xm5.ico", "."),
    ],
    # CredRead constructs the LastWritten timestamp via dynamically imported pywin32 modules.
    hiddenimports=['winrt._winrt', 'winrt.windows.foundation.collections', 'zeroconf.asyncio',
                   'win32api', 'win32timezone'],
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=[],
    noarchive=False,
    optimize=0,
)
pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name='XM5 Connect',
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=True,
    console=False,
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
    icon=['xm5.ico'],
)
coll = COLLECT(
    exe,
    a.binaries,
    a.datas,
    strip=False,
    upx=True,
    upx_exclude=[],
    name='XM5 Connect',
)
