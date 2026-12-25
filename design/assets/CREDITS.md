# 3D 资产与署名 / 3D Assets & Credits

## wh1000xm5.glb
- 原始模型 / Source: **"Sony wh 1000xm5"** by **Angelica_Andreasson**
  https://sketchfab.com/3d-models/sony-wh-1000xm5-6012e71450874d7594968a607d9fffce
- 许可证 / License: **CC-BY 4.0** — http://creativecommons.org/licenses/by/4.0/
- 修改 / Changes: 用 [`optimize_model.mjs`](../tools/optimize_model.mjs) 将 472,038 个三角面精简至 101,042 个。保留耳罩外侧曲面、圆角、磨砂法线图、透明标记及 L/R 下方的铰链曲面，合并 USB-C 金属件，清理冗余顶点属性，按材质压缩贴图。用 [`gen_colorways.mjs`](../tools/gen_colorways.mjs) 重新计算四款配色的[材质系数](colorways.json)。

> CC-BY 要求注明出处：两端「关于 / 第三方许可」页面必须显示上面的作者、来源链接、许可证，并说明模型经过修改。

## 重新生成 / Regenerate
```powershell
cd design\tools
npm.cmd install
node optimize_model.mjs ..\mockup\models\a_angelica.glb ..\assets\wh1000xm5.glb
node gen_colorways.mjs ..\assets\wh1000xm5.glb ..\assets\colorways.json
```
