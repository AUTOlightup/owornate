import dev.codex.watchtheme.CornerGeometry;
import dev.codex.watchtheme.ThemePalette;
import hct.Hct;
import java.util.Arrays;

/**
 * WatchTheme 核心纯 Java 逻辑（CornerGeometry + ThemePalette）离线回归验证，无 Android 依赖。
 */
public final class WatchThemeHelperTest {

  private static final float SCREEN_W = 402f;
  private static final float SCREEN_H = 476f;
  private static final float OUTER_RADIUS = 73f;
  private static final float MINIMUM = 32f;

  private static final int[] SEEDS = {
    0xFFEBC16C,
    0xFF91BDFF,
    0xFFBCA8F5,
    0xFF99D5B4,
    0xFFEFA898,
    0xFFE3E9F1,
    0xFFF0BD50
  };

  private static final String[] NAMES = {
    "暖金 EBC16C", "雾蓝 91BDFF", "淡紫 BCA8F5", "薄荷 99D5B4", "珊瑚 EFA898", "月白 E3E9F1", "实际 F0BD50"
  };

  private static final int[][] EXPECTED = {
    {0xFFEBC16C, 0xFF402D00, 0xFF2A251D, 0xFFEBE1D4, 0xFF5C4200, 0xFFB3AA9E, 0xFF7D766B, 0xFFF8EFE7},
    {0xFFA6C8FF, 0xFF01315E, 0xFF23262B, 0xFFE1E2E9, 0xFF224876, 0xFFAAABB1, 0xFF75777D, 0xFFF1F0F4},
    {0xFFCEBDFE, 0xFF35275D, 0xFF27252B, 0xFFE6E1E9, 0xFF4C3E76, 0xFFAEA9B1, 0xFF79767D, 0xFFF4EFF4},
    {0xFF8FD5B0, 0xFF003824, 0xFF212723, 0xFFDEE4DE, 0xFF005236, 0xFFA7ADA7, 0xFF737874, 0xFFEFF1ED},
    {0xFFFFB4A3, 0xFF561F12, 0xFF2D2321, 0xFFF1DFDB, 0xFF733426, 0xFFB8A8A4, 0xFF827471, 0xFFFBEEEB},
    {0xFF97CCF8, 0xFF00344F, 0xFF22262A, 0xFFE0E3E8, 0xFF004B71, 0xFFA8ABB0, 0xFF74777C, 0xFFF0F0F3},
    {0xFFEBC16C, 0xFF402D00, 0xFF2A251D, 0xFFEBE1D4, 0xFF5C4200, 0xFFB3AA9E, 0xFF7D766B, 0xFFF8EFE7}
  };

  private static int checks = 0;
  private static int failures = 0;

  public static void main(String[] args) {
    testControlCenterGridCorners();
    testConcentricOuterCorner();
    testAsymmetricRatioGuard();
    testGlobalMinimumAndMirrorSymmetry();
    testThemePaletteAnchors();
    testGrayscaleIdempotency();
    testPremultipliedAlphaFiltering();
    testTransparentFallback();

    System.out.println("WatchThemeHelperTest: " + (checks - failures) + "/" + checks + " checks passed");
    if (failures > 0) {
      System.out.println("RESULT: FAIL");
      System.exit(1);
    }
    System.out.println("RESULT: OK");
  }

  /** 3x3 控制中心全格圆角：第三行左下角/右下角固定对称 32x32，彻底消除 42x17 扁椭圆。 */
  private static void testControlCenterGridCorners() {
    float[] xs = {31f, 151f, 271f};
    float[] ys = {88f, 204f, 320f};
    for (int row = 0; row < 3; row++) {
      for (int col = 0; col < 3; col++) {
        float[] axes = CornerGeometry.axes(SCREEN_W, SCREEN_H, xs[col], ys[row], 100f, 100f, OUTER_RADIUS, MINIMUM);
        for (int corner = 0; corner < 4; corner++) {
          check("grid(" + row + "," + col + ") corner " + corner + " rx == 32", Math.abs(axes[corner] - MINIMUM) < 1e-4f);
          check("grid(" + row + "," + col + ") corner " + corner + " ry == 32", Math.abs(axes[corner + 4] - MINIMUM) < 1e-4f);
        }
      }
    }
    // 明确核验第三行左下角与右下角（bottom = 476 - 320 - 100 = 56）。
    float[] bottomLeft = CornerGeometry.axes(SCREEN_W, SCREEN_H, 31f, 320f, 100f, 100f, OUTER_RADIUS, MINIMUM);
    float[] bottomRight = CornerGeometry.axes(SCREEN_W, SCREEN_H, 271f, 320f, 100f, 100f, OUTER_RADIUS, MINIMUM);
    float[] expectedSymmetric = {32f, 32f, 32f, 32f, 32f, 32f, 32f, 32f};
    check("row3 bottom-left exact 32x32", Arrays.equals(bottomLeft, expectedSymmetric));
    check("row3 bottom-right exact 32x32", Arrays.equals(bottomRight, expectedSymmetric));
  }

  /** 真实贴角同心圆角：(20, 20, 120, 120) 左上角输出 53x53，(20, 20, 100, 100) 被半宽夹紧为 50x50。 */
  private static void testConcentricOuterCorner() {
    float[] axes = CornerGeometry.axes(SCREEN_W, SCREEN_H, 20f, 20f, 120f, 120f, OUTER_RADIUS, MINIMUM);
    check("concentric TL rx == 53", Math.abs(axes[0] - 53f) < 1e-4f);
    check("concentric TL ry == 53", Math.abs(axes[4] - 53f) < 1e-4f);
    for (int corner = 1; corner < 4; corner++) {
      check("concentric non-TL rx == 32", Math.abs(axes[corner] - MINIMUM) < 1e-4f);
      check("concentric non-TL ry == 32", Math.abs(axes[corner + 4] - MINIMUM) < 1e-4f);
    }
    float[] clampedAxes = CornerGeometry.axes(SCREEN_W, SCREEN_H, 20f, 20f, 100f, 100f, OUTER_RADIUS, MINIMUM);
    check("concentric 100x100 TL rx clamped == 50", Math.abs(clampedAxes[0] - 50f) < 1e-4f);
    check("concentric 100x100 TL ry clamped == 50", Math.abs(clampedAxes[4] - 50f) < 1e-4f);
  }

  /** 非对称贴角纵横比保护：(10, 38, 100, 100) 左上角 rx <= ry * 1.35 且均 >= 32。 */
  private static void testAsymmetricRatioGuard() {
    float[] axes = CornerGeometry.axes(SCREEN_W, SCREEN_H, 10f, 38f, 100f, 100f, OUTER_RADIUS, MINIMUM);
    float rx = axes[0];
    float ry = axes[4];
    check("asymmetric TL rx >= 32", rx >= MINIMUM);
    check("asymmetric TL ry >= 32", ry >= MINIMUM);
    check("asymmetric TL ry == 35", Math.abs(ry - 35f) < 1e-4f);
    check("asymmetric TL rx <= ry * 1.35", rx <= ry * 1.35f + 1e-4f);
    check("asymmetric TL rx clamped to 35*1.35", Math.abs(rx - 35f * 1.35f) < 1e-4f);
  }

  /** 全局下限与左右镜像对称。 */
  private static void testGlobalMinimumAndMirrorSymmetry() {
    float[] xs = {0f, 10f, 20f, 31f, 80f, 151f};
    float[] ys = {0f, 15f, 31f, 88f, 204f, 320f, 356f};
    float[] widths = {40f, 100f, 160f};
    float[] heights = {40f, 100f, 140f};
    for (float w : widths) {
      for (float h : heights) {
        float minX = Math.min(MINIMUM, w / 2f);
        float minY = Math.min(MINIMUM, h / 2f);
        for (float x : xs) {
          for (float y : ys) {
            if (x + w > SCREEN_W || y + h > SCREEN_H) {
              continue;
            }
            float[] left = CornerGeometry.axes(SCREEN_W, SCREEN_H, x, y, w, h, OUTER_RADIUS, MINIMUM);
            float mirrorX = SCREEN_W - x - w;
            float[] right = CornerGeometry.axes(SCREEN_W, SCREEN_H, mirrorX, y, w, h, OUTER_RADIUS, MINIMUM);
            for (int c = 0; c < 4; c++) {
              check("global min rx (" + x + "," + y + ")", left[c] + 1e-4f >= minX);
              check("global min ry (" + x + "," + y + ")", left[c + 4] + 1e-4f >= minY);
            }
            check("mirror TL/TR rx", Math.abs(left[0] - right[1]) < 1e-4f);
            check("mirror TR/TL rx", Math.abs(left[1] - right[0]) < 1e-4f);
            check("mirror BR/BL rx", Math.abs(left[2] - right[3]) < 1e-4f);
            check("mirror BL/BR rx", Math.abs(left[3] - right[2]) < 1e-4f);
            check("mirror TL/TR ry", Math.abs(left[4] - right[5]) < 1e-4f);
            check("mirror TR/TL ry", Math.abs(left[5] - right[4]) < 1e-4f);
            check("mirror BR/BL ry", Math.abs(left[6] - right[7]) < 1e-4f);
            check("mirror BL/BR ry", Math.abs(left[7] - right[6]) < 1e-4f);
          }
        }
      }
    }
  }

  /** ThemePalette 全部 7 个预设/实机种子逐字段回归。 */
  private static void testThemePaletteAnchors() {
    for (int i = 0; i < SEEDS.length; i++) {
      ThemePalette p = ThemePalette.fromSeed(SEEDS[i]);
      int[] e = EXPECTED[i];
      String tag = NAMES[i];
      check(tag + " seed", p.seed == SEEDS[i]);
      check(tag + " active", p.active == e[0]);
      check(tag + " onActive", p.onActive == e[1]);
      check(tag + " off", p.off == e[2]);
      check(tag + " onOff", p.onOff == e[3]);
      check(tag + " track", p.track == e[4]);
      check(tag + " secondary", p.secondary == e[5]);
      check(tag + " muted", p.muted == e[6]);
      check(tag + " status", p.status == e[7]);
    }
  }

  /** 黑白/灰阶表盘幂等：无视旧色 fallbackSeed，固定回退 NEUTRAL_SEED 的无彩色高对比色阶。 */
  private static void testGrayscaleIdempotency() {
    int[] blackPixels = new int[64];
    Arrays.fill(blackPixels, 0xFF000000);
    int[] whitePixels = new int[64];
    Arrays.fill(whitePixels, 0xFFFFFFFF);
    int[] gradientPixels = new int[64];
    for (int i = 0; i < gradientPixels.length; i++) {
      int g = (i * 255) / (gradientPixels.length - 1);
      gradientPixels[i] = 0xFF000000 | (g << 16) | (g << 8) | g;
    }

    ThemePalette neutral = ThemePalette.fromSeed(ThemePalette.NEUTRAL_SEED);
    check("neutral active achromatic", isPureGray(neutral.active));
    check("neutral track achromatic", isPureGray(neutral.track));
    check("neutral status achromatic", isPureGray(neutral.status));
    check("neutral active/onActive contrast >= 4.5", contrast(neutral.active, neutral.onActive) >= 4.5);
    check("neutral off/onOff contrast >= 4.5", contrast(neutral.off, neutral.onOff) >= 4.5);
    check("neutral status on black >= 10", contrast(0xFF000000, neutral.status) >= 10.0);

    int[][] inputs = {blackPixels, whitePixels, gradientPixels};
    String[] tags = {"black", "white", "gradient"};
    for (int i = 0; i < inputs.length; i++) {
      ThemePalette fromGold = ThemePalette.fromPixels(inputs[i], 0xFFF0BD50);
      ThemePalette fromBlue = ThemePalette.fromPixels(inputs[i], 0xFF4285F4);
      check(tags[i] + " idempotent across fallbacks", samePalette(fromGold, fromBlue));
      check(tags[i] + " seed == NEUTRAL_SEED", fromGold.seed == ThemePalette.NEUTRAL_SEED);
      check(tags[i] + " matches neutral palette", samePalette(fromGold, neutral));
    }
  }

  /** 半透明边缘像素按黑底预乘：alpha=128 亮红边缘不被放大为亮红干扰主体蓝。 */
  private static void testPremultipliedAlphaFiltering() {
    // 全部为 alpha=128 的亮红像素时，黑底预乘后亮度减半（~0xFF800000），绝不会产出 0xFFFF0000。
    int[] fringeOnly = new int[64];
    Arrays.fill(fringeOnly, 0x80FF0000);
    ThemePalette fringePalette = ThemePalette.fromPixels(fringeOnly, ThemePalette.NEUTRAL_SEED);
    check("alpha=128 red fringe is premultiplied dark red", fringePalette.seed != 0xFFFF0000);
    check("alpha=128 red fringe seed tone is darkened", Hct.fromInt(fringePalette.seed).getTone() < 35.0);

    // 蓝底主体 + 半透明红边：主体蓝色不被半透明亮红干扰夺色。
    int[] mixed = new int[100];
    for (int i = 0; i < 65; i++) {
      mixed[i] = 0xFF2B6CB0;
    }
    for (int i = 65; i < 100; i++) {
      mixed[i] = 0x80FF0000;
    }
    ThemePalette mixedPalette = ThemePalette.fromPixels(mixed, ThemePalette.NEUTRAL_SEED);
    double seedHue = Hct.fromInt(mixedPalette.seed).getHue();
    double blueHue = Hct.fromInt(0xFF2B6CB0).getHue();
    check("mixed premultiplied fringe preserves dominant blue hue", hueDistance(seedHue, blueHue) < 25.0);
  }

  /** 全透明或空像素数组正确回退到传入的 fallbackSeed。 */
  private static void testTransparentFallback() {
    int[] empty = new int[0];
    int[] transparent = new int[32];
    Arrays.fill(transparent, 0x40FF0000);

    ThemePalette expected = ThemePalette.fromSeed(0xFF4285F4);
    ThemePalette fromEmpty = ThemePalette.fromPixels(empty, 0xFF4285F4);
    ThemePalette fromTransparent = ThemePalette.fromPixels(transparent, 0xFF4285F4);
    check("empty pixels fallback", samePalette(expected, fromEmpty) && fromEmpty.seed == 0xFF4285F4);
    check("transparent pixels fallback", samePalette(expected, fromTransparent) && fromTransparent.seed == 0xFF4285F4);
  }

  private static boolean samePalette(ThemePalette a, ThemePalette b) {
    return a.seed == b.seed
        && a.active == b.active
        && a.onActive == b.onActive
        && a.off == b.off
        && a.onOff == b.onOff
        && a.track == b.track
        && a.secondary == b.secondary
        && a.muted == b.muted
        && a.status == b.status;
  }

  private static boolean isPureGray(int argb) {
    int r = (argb >> 16) & 0xFF;
    int g = (argb >> 8) & 0xFF;
    int b = argb & 0xFF;
    return r == g && g == b;
  }

  private static double luminance(int argb) {
    return 0.2126 * channel((argb >> 16) & 0xFF)
        + 0.7152 * channel((argb >> 8) & 0xFF)
        + 0.0722 * channel(argb & 0xFF);
  }

  private static double channel(int component) {
    double value = component / 255.0;
    return value <= 0.03928 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
  }

  private static double contrast(int a, int b) {
    double la = luminance(a);
    double lb = luminance(b);
    return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
  }

  private static double hueDistance(double a, double b) {
    double diff = Math.abs(a - b) % 360.0;
    return diff > 180.0 ? 360.0 - diff : diff;
  }

  private static void check(String name, boolean condition) {
    checks++;
    if (!condition) {
      failures++;
      System.out.println("FAIL: " + name);
    }
  }
}
