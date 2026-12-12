# Screenshots

These images are used by the README section "让它真的动起来（0.1.7）".

| File | What it shows |
|---|---|
| `blender-loading.jpg` | Blender mid-build: camera view, only part of the model exists, header says "AI 生成 3D 模型加载中", amber badge top right |
| `blender-success.jpg` | The same viewport when the last command landed: "生成完成", badge turned blue with a check mark |
| `blender-render.jpg` | The rendered result (900×900, EEVEE, 24 samples) |
| `clion-generating.jpg` | CLion: frosted-glass card in the editor, "AI 正在生成 3D 模型 / status · cleon_demo" |
| `clion-done.jpg` | The same card after `final:true`: title turned blue, bar full |

All five were captured on a Mac mini M2 (8 GB) running macOS 26.3,
Blender 4.5.17 LTS and CLion 2026.2, during one real run of
`blender-addon/test_bridge.sh` forwarded through `/blender/exec`.
