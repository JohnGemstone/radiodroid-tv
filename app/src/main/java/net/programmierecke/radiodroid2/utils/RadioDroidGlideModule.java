package net.programmierecke.radiodroid2.utils;

import android.content.Context;
import android.graphics.Bitmap;

import androidx.annotation.NonNull;

import com.bumptech.glide.Glide;
import com.bumptech.glide.Registry;
import com.bumptech.glide.annotation.Excludes;
import com.bumptech.glide.annotation.GlideModule;
import com.bumptech.glide.integration.okhttp3.OkHttpLibraryGlideModule;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.module.AppGlideModule;
import com.bumptech.glide.util.ByteBufferUtil;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Teaches Glide to decode SVG station logos.
 *
 * The OkHttp integration is excluded so that adding this module doesn't also
 * switch Glide's network stack: it keeps fetching images the way it did before.
 */
@GlideModule
@Excludes(OkHttpLibraryGlideModule.class)
public class RadioDroidGlideModule extends AppGlideModule {

    @Override
    public void registerComponents(@NonNull Context context, @NonNull Glide glide, @NonNull Registry registry) {
        SvgBitmapDecoder svgDecoder = new SvgBitmapDecoder(glide.getBitmapPool());

        // Network loads arrive as a stream; loads from Glide's disk cache may arrive
        // as a ByteBuffer, so register for both or cached SVGs would fail to decode.
        registry.prepend(Registry.BUCKET_BITMAP, java.io.InputStream.class, Bitmap.class, svgDecoder);
        registry.prepend(Registry.BUCKET_BITMAP, ByteBuffer.class, Bitmap.class,
                new ResourceDecoder<ByteBuffer, Bitmap>() {
                    @Override
                    public boolean handles(@NonNull ByteBuffer source, @NonNull Options options) throws IOException {
                        return svgDecoder.handles(ByteBufferUtil.toStream(source), options);
                    }

                    @Override
                    public Resource<Bitmap> decode(@NonNull ByteBuffer source, int width, int height, @NonNull Options options) throws IOException {
                        return svgDecoder.decode(ByteBufferUtil.toStream(source), width, height, options);
                    }
                });
    }

    @Override
    public boolean isManifestParsingEnabled() {
        return false;
    }
}
