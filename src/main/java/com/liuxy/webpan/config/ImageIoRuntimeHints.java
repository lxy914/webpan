package com.liuxy.webpan.config;

import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;
import com.twelvemonkeys.imageio.stream.BufferedFileImageInputStreamSpi;
import com.twelvemonkeys.imageio.stream.BufferedInputStreamImageInputStreamSpi;
import com.twelvemonkeys.imageio.stream.BufferedRAFImageInputStreamSpi;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * native image 下 ImageIO 的 SPI 反射提示。
 * <p>
 * GraalVM reachability metadata 仓库只有 TwelveMonkeys 的 core/jpeg/metadata（3.9.4），
 * 没有 imageio-webp（本项目用 3.12.0）。ServiceLoader 在 native 里实例化
 * {@code WebPImageReaderSpi} 时缺构造器反射，会让 IIORegistry 的静态初始化失败，
 * 表现为 “Could not initialize class javax.imageio.ImageIO”。
 */
public class ImageIoRuntimeHints implements RuntimeHintsRegistrar {

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        // TwelveMonkeys 3.12 不带 native-image 元数据，ServiceLoader 实例化这些 SPI 需要构造器反射
        hints.reflection().registerType(WebPImageReaderSpi.class, MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        hints.reflection().registerType(BufferedFileImageInputStreamSpi.class, MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        hints.reflection().registerType(BufferedRAFImageInputStreamSpi.class, MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        hints.reflection().registerType(BufferedInputStreamImageInputStreamSpi.class, MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        // 该类包私有（无法编译期引用），只是 imageio-core 的 profile 激活钩子；版本差异下允许缺失
        try {
            hints.reflection().registerType(
                    Class.forName("com.twelvemonkeys.imageio.color.ProfileDeferralActivator$Spi", false, classLoader),
                    MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
        } catch (ClassNotFoundException ignored) {
            // 可选 SPI，忽略
        }
        // 确保 ServiceLoader 能读到插件声明（classpath 上的 META-INF/services）
        hints.resources().registerPattern("META-INF/services/javax.imageio.spi.*");
    }
}
