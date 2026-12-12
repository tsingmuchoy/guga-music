# Apollo 液态玻璃：曲面透射

- [pbrt 4e：Specular Reflection and Transmission](https://pbr-book.org/4ed/Reflection_Models/Specular_Reflection_and_Transmission)：从圆角斜面的法线和斯涅尔定律算透射位移。红、绿、蓝的折射率略有差异；为手机上的边缘可见性，只放大三者相对绿光的差值，不对显示内容描彩边。
- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) 与 [QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android)：对照开源实现的局部圆角透镜、多通道采样与背景捕获。Apollo 保留先前基于 QWEA0（MIT）的背景记录管线；本次的光学计算重新实现，不引入 Compose、AAR 或额外素材。
- [Android RuntimeShader](https://developer.android.com/reference/android/graphics/RuntimeShader)：API 33+ 以 AGSL 对真实背景绘制结果取样；不是现场光学的全谱、双界面或多次反射模拟。中心没有几何形变，前景文字、按钮与点击区在独立一层；队列只在列表上下沿对滑过的内容折射，中心不重新采样。圆角法线由 SDF 解析获得，避免每像素四次差分；中心一次采样，曲面边缘三次。通透度高时跳过模糊。
- “设置 → 主题配色 → 玻璃通透度”在支持的玻璃主题中显示。滑块调节雾度与底色吸收，不用整层降低透明度，且不关闭折射或边缘高光。设置保留在本机；Android 8.1–12 和不支持着色器的设备保留兼容玻璃样式。使用带明暗区域的实时示意图检查通透度，色散只出现在边缘有明暗细节的位置。
