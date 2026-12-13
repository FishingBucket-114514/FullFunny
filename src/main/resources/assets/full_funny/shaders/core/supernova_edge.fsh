#version 330

// full_funny:supernova_edge —— 边圈片元着色器。
//
// 26.1.2 版把「8 个偏移几何副本」换成等价的屏幕空间算法（详见
// SupernovaWarhammerOutlineRenderer 类注释「算法差异」），所以这里只需要两张纹理：
//   Sampler0 = 本帧捕获的「标记实体剪影」：RGB = 最近标记生物的标记色，
//             A = 该像素有没有标记生物（1 / 0，贴图 alpha 定形过）；
//   Sampler1 = 剪影目标的深度：该像素最近标记实体的真实深度。
//
// 片元逻辑（和 1.21.1 版一一对应）：
//   1) 像素落在剪影内部 → 丢弃。这就是旧版「副本按屏幕 UV 采样剪影、丢掉内部像素」，
//      每个方向只剩「自己多出来的那一个月牙」，八个拼成一圈；
//   2) 八个方向各朝剪影「看」Δ 像素：<b>沿方向逐像素步进</b>，命中剪影的方向里取深度最近的。
//      它的颜色就是描边颜色（= 那只生物的分组色），它的深度就是描边片元的深度；
//      ★ 早期版本只取「恰好 Δ 像素」那一个采样点 —— 远景的飞盘在屏幕上只有一条两像素宽的
//      细线，单点采样经常整个方向都落空，画出来是断开的几段，看着像一个「箭头」
//      （玩家截图反馈）。改成沿方向步进（形态学膨胀）后，半径内任意位置都能命中，边圈连续；
//   3) gl_FragDepth = 那个源像素的实体深度，交给管线的 LEQUAL 深度测试去挡：
//      墙 / 更近的生物挡住描边，更远的生物被描边压住；且不写深度（不污染场景深度，
//      之后画的手持物 / 粒子 / 水照常盖住）。★ 这条 pass 必须排在实体全部画完之后
//      （AfterTranslucentFeatures）—— 生物还没画时主深度里没有生物深度，
//      后面任何一只生物都会把描边盖掉，详见 Java 侧类注释「怎么做到能遮挡」。
//   4) 输出 alpha = OUTLINE_ALPHA（240/255，由 Java 侧通过 SupernovaParams 传进来；
//      26.1.2 的 DynamicTransforms.ColorModulator 被硬编码成 (1,1,1,1)，旧的
//      RenderSystem.setShaderColor 全局着色器颜色已经不存在了）。

uniform sampler2D Sampler0;
uniform sampler2D Sampler1;

// std140 UBO：x = 描边像素宽度（配置项 outline_thickness），y = 描边不透明度。
layout(std140) uniform SupernovaParams {
    vec4 Params;
};

in vec2 screenUV;

out vec4 fragColor;

// 八个偏移方向：右 / 左 / 上 / 下 + 四个对角线（和 Java 侧 OFFSETS 一一对应）。
const vec2 DIRS[8] = vec2[8](
    vec2(1.0, 0.0), vec2(-1.0, 0.0), vec2(0.0, 1.0), vec2(0.0, -1.0),
    vec2(1.0, 1.0), vec2(1.0, -1.0), vec2(-1.0, 1.0), vec2(-1.0, -1.0)
);

// 对角线方向的归一化系数：让斜向和正交偏移同样多的「像素」。
const float DIAGONAL_SCALE = 0.70710678;

// 每个方向最多往回走几步（8 步足够覆盖 32 像素；更宽的配置按上限截断）。
const int STEP_COUNT = 8;
// 辉光层最宽到 3.4 × 16 ≈ 54 像素，超过 32 之后再宽也看不出来，直接截断省采样。
const float MAX_RADIUS_PIXELS = 32.0;

void main() {
    vec2 texel = 1.0 / vec2(textureSize(Sampler0, 0));

    // 1) 内部丢弃：剪影内部一律不画（这是「轮廓色大片盖住生物」从结构上不可能的根因）。
    if (texture(Sampler0, screenUV).a > 0.0) {
        discard;
    }

    // ★ 1.5) 剪影内部的「镂空 / 夹层」不是外轮廓，不能描。
    //   玩家反馈：穿盔甲的僵尸类生物头部出现两条紫线，外面一条贴着更外层的壳，
    //   里面一条贴着头盔/头，中间空着一截背景。根因是外壳与本体是两片剪影，
    //   夹层被当成外部背景，于是两侧各描了一条边。
    //   ★ 本轮又修「描空」：生物自己的手臂 / 头 / 躯干之间也会露出背景细缝，
    //   旧判据要求「相对方向命中的两处深度接近」才算夹层 —— 但手臂在躯干前面、
    //   头在躯干上面，深度本来就差半格到一格，于是这些缝全被判成外部背景，
    //   描边就画进了模型内部（玩家截图里横穿身体的那几条紫线）。
    //   现在的判据是「被完全包住 + 包住它的还是同一只生物」两个条件同时成立：
    //     a) 8 个方向**全部**在半径内命中剪影。只要有一个方向是空的（凸角 / 模型
    //        外侧 / 手指缝隙的开口），这个像素就是真正的外轮廓，必须保留 ——
    //        早期用「≥7 个方向命中」会把凸角也误吃掉，描边在角上缺一段。
    //     b) 相对方向的两处剪影深度在「同一只生物前后部位」的量级内。
    //   小镂空（贴图透明洞、装备缝隙）两条都满足 → 丢弃；
    //   两只不同距离的生物夹出的空隙深度差大 → 保留（不会被误吃）。
    //   半透明层在剪影深度里是清屏值 1.0（不写深度），这种像素不做深度比较。
    const int HOLE_RADIUS = 14;
    // 原始深度是非线性的（远处挤在 1 附近），固定 eps 在远处会过于宽松。
    // 用 1-depth 做尺度：它正比于 near/距离，于是「相对深度差」≈ 距离差/距离，
    // 远近目都用同一把尺子。★ 从 0.08 放宽到 0.35：同一只生物的手臂 / 头与躯干
    // 前后差 0.5~1 格时相对差约 0.15~0.3，必须仍算「同一个夹层」；
    // 两只相距 2 格以上的生物相对差 > 0.5，仍会被区分开。
    const float DEPTH_REL_EPS = 0.35;

    float depths[8];
    int hitCount = 0;
    for (int i = 0; i < 8; i++) {
        vec2 dir = DIRS[i];
        float scale = (dir.x != 0.0 && dir.y != 0.0) ? DIAGONAL_SCALE : 1.0;
        depths[i] = 2.0;
        for (int s = 1; s <= HOLE_RADIUS; s++) {
            vec2 uv = screenUV + dir * (float(s) * scale) * texel;
            if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
                break;
            }
            if (texture(Sampler0, uv).a > 0.0) {
                depths[i] = texture(Sampler1, uv).r;
                hitCount++;
                break;
            }
        }
    }

    // a) 必须八个方向全命中才算「被包住」。凸角 / 模型外侧总有一个方向是空的。
    if (hitCount == 8) {
        const int OPP_A[4] = int[4](0, 2, 4, 5);
        const int OPP_B[4] = int[4](1, 3, 7, 6);
        for (int k = 0; k < 4; k++) {
            float da = depths[OPP_A[k]];
            float db = depths[OPP_B[k]];
            float depthScale = 1.0 - min(da, db);
            bool depthOk = (da >= 0.999 || db >= 0.999)
                    || abs(da - db) <= (0.00002 + DEPTH_REL_EPS * depthScale);
            // b) 相对方向的两片剪影属于同一只生物 ⇒ 这是它身体内部的夹层。
            if (depthOk) {
                discard;
            }
        }
    }

    float pixels = clamp(Params.x, 0.0, MAX_RADIUS_PIXELS);
    // 每步多大：正常配置（3.5）就是 1 像素，宽描边摊成若干步，最多 8 步走完全程。
    float stepLen = max(pixels / float(STEP_COUNT), 1.0);

    // 2) 八个方向各往回步进，取「最近命中」的那个方向里深度最近的像素。
    float bestDepth = 2.0;
    vec4 bestColor = vec4(0.0);
    for (int i = 0; i < 8; i++) {
        vec2 dir = DIRS[i];
        // 旧实现是「把几何往 dir 方向推 Δ 像素」，等价于「在像素 p 处往反方向看 Δ 像素」。
        float scale = (dir.x != 0.0 && dir.y != 0.0) ? DIAGONAL_SCALE : 1.0;
        for (int s = 1; s <= STEP_COUNT; s++) {
            float dist = min(stepLen * float(s), pixels);
            vec2 sourceUV = screenUV - dir * (dist * scale) * texel;
            vec4 sampleColor = texture(Sampler0, sourceUV);
            if (sampleColor.a > 0.0) {
                float sampleDepth = texture(Sampler1, sourceUV).r;
                if (sampleDepth < bestDepth) {
                    bestDepth = sampleDepth;
                    bestColor = sampleColor;
                }
                break;
            }
            if (stepLen * float(s) >= pixels) {
                break;
            }
        }
    }
    if (bestColor.a <= 0.0) {
        // 八个方向都没命中剪影 ⇒ 不是边圈像素。
        discard;
    }

    // 3) 深度：用源像素处实体的真实深度做 LEQUAL 测试（不写深度由管线控制）。
    //    ★ 半透明层（史莱姆那圈放大的 jelly 外壳）在剪影里只有颜色、没有深度：
    //      原版半透明实体不写深度，剪影目标的深度附件在那个位置仍是清屏值 1.0。
    //      以前这里直接「深度 >= 1 就丢弃」，于是描边只剩内部那层不透明模型的轮廓
    //      （玩家反馈「史莱姆只有内部发光」）。现在把这种像素的深度留成 1.0，
    //      交给管线的 LEQUAL 去和主画面深度比较：墙 / 更近的生物照样挡住它，
    //      背景（清屏 1.0）则通过 —— 外壳的轮廓就画出来了。
    float outlineDepth = bestDepth;
    if (outlineDepth >= 1.0) {
        outlineDepth = 1.0;
    }
    gl_FragDepth = outlineDepth;
    // 4) 纯标记色 + 固定不透明度（不掺任何光照 / 色调映射）。
    fragColor = vec4(bestColor.rgb, Params.y);
}
