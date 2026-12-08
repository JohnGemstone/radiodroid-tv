package net.programmierecke.radiodroid2.utils;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.resource.bitmap.BitmapResource;
import com.bumptech.glide.request.target.Target;
import com.caverock.androidsvg.PreserveAspectRatio;
import com.caverock.androidsvg.RenderOptions;
import com.caverock.androidsvg.SVG;
import com.caverock.androidsvg.SVGParseException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Renders SVG station logos to bitmaps, so they go through the same transforms
 * (crop, rounded corners, circles) as PNG and JPEG logos. Many stations in the
 * Radio Browser directory, BBC ones among them, only list an SVG logo.
 */
public class SvgBitmapDecoder implements ResourceDecoder<InputStream, Bitmap> {

    // How far into the file to look for the <svg> tag: past an XML declaration,
    // a doctype or a comment block.
    private static final int SNIFF_BYTES = 4096;
    // Size to render at when the caller doesn't say (Target.SIZE_ORIGINAL).
    private static final int DEFAULT_SIZE = 512;
    // Keep a huge declared size from turning into a huge bitmap.
    private static final int MAX_SIZE = 2048;

    private final BitmapPool bitmapPool;

    public SvgBitmapDecoder(BitmapPool bitmapPool) {
        this.bitmapPool = bitmapPool;
    }

    @Override
    public boolean handles(@NonNull InputStream source, @NonNull Options options) throws IOException {
        // Glide rewinds the stream before decode(), so reading ahead here is safe.
        byte[] head = new byte[SNIFF_BYTES];
        int read = 0;
        while (read < head.length) {
            int n = source.read(head, read, head.length - read);
            if (n < 0) break;
            read += n;
        }
        String text = new String(head, 0, read, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        return text.contains("<svg");
    }

    @Nullable
    @Override
    public Resource<Bitmap> decode(@NonNull InputStream source, int width, int height, @NonNull Options options) throws IOException {
        SVG svg;
        try {
            svg = SVG.getFromInputStream(source);
        } catch (SVGParseException e) {
            throw new IOException("Cannot parse SVG", e);
        }

        float intrinsicWidth = svg.getDocumentWidth();
        float intrinsicHeight = svg.getDocumentHeight();
        RectF viewBox = svg.getDocumentViewBox();
        if ((intrinsicWidth <= 0 || intrinsicHeight <= 0) && viewBox != null) {
            intrinsicWidth = viewBox.width();
            intrinsicHeight = viewBox.height();
        }
        if (intrinsicWidth <= 0 || intrinsicHeight <= 0) {
            intrinsicWidth = DEFAULT_SIZE;
            intrinsicHeight = DEFAULT_SIZE;
        }
        // Without a viewBox, androidsvg draws at the declared size and doesn't scale.
        if (viewBox == null) {
            svg.setDocumentViewBox(0, 0, intrinsicWidth, intrinsicHeight);
        }
        // A fixed width/height on the root element (Noods: width="55" height="32")
        // would win over the viewport given at render time and draw the logo at
        // that tiny size in the corner; make it fill whatever viewport we pass.
        try {
            svg.setDocumentWidth("100%");
            svg.setDocumentHeight("100%");
        } catch (SVGParseException e) {
            throw new IOException("Cannot resize SVG", e);
        }

        float aspect = intrinsicWidth / intrinsicHeight;
        boolean widthKnown = width > 0 && width != Target.SIZE_ORIGINAL;
        boolean heightKnown = height > 0 && height != Target.SIZE_ORIGINAL;
        int outWidth;
        int outHeight;
        if (widthKnown && heightKnown) {
            outWidth = width;
            outHeight = height;
        } else if (widthKnown) {
            outWidth = width;
            outHeight = Math.round(width / aspect);
        } else if (heightKnown) {
            outHeight = height;
            outWidth = Math.round(height * aspect);
        } else if (aspect >= 1) {
            outWidth = DEFAULT_SIZE;
            outHeight = Math.round(DEFAULT_SIZE / aspect);
        } else {
            outHeight = DEFAULT_SIZE;
            outWidth = Math.round(DEFAULT_SIZE * aspect);
        }
        float scaleDown = Math.min(1f, (float) MAX_SIZE / Math.max(outWidth, outHeight));
        outWidth = Math.max(1, Math.round(outWidth * scaleDown));
        outHeight = Math.max(1, Math.round(outHeight * scaleDown));

        // Fit the whole logo inside the requested box, centred on a transparent
        // background, so a later centre crop doesn't cut off part of a wordmark.
        Bitmap bitmap = bitmapPool.get(outWidth, outHeight, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        RenderOptions renderOptions = RenderOptions.create()
                .viewPort(0, 0, outWidth, outHeight)
                .preserveAspectRatio(PreserveAspectRatio.LETTERBOX);
        svg.renderToCanvas(canvas, renderOptions);
        return BitmapResource.obtain(bitmap, bitmapPool);
    }
}
