package com.videolibrary.app;

import android.content.ContentUris;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;

/** Un vídeo leído de MediaStore. */
final class VideoItem {
    final long id;
    final String name;
    final long durationMs;
    final long size;
    final long dateMs;
    final long addedMs;
    final String bucketId;
    final String bucketName;
    final String relPath;
    final int width;
    final int height;
    final String mime;
    final Uri uri;
    final String uriString;

    VideoItem(long id, String name, long durationMs, long size, long dateMs, long addedMs, String bucketId,
              String bucketName, String relPath, int width, int height, String mime) {
        this.id = id;
        this.name = name != null ? name : ("video_" + id);
        this.durationMs = durationMs;
        this.size = size;
        this.dateMs = dateMs;
        this.addedMs = addedMs;
        this.bucketId = bucketId != null ? bucketId : "";
        this.bucketName = bucketName != null ? bucketName : "";
        this.relPath = relPath != null ? relPath : "";
        this.width = width;
        this.height = height;
        this.mime = mime;
        this.uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
        this.uriString = uri.toString();
    }

    String baseName() {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    String extension() {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot) : "";
    }

    /** Ruta probable en el almacenamiento principal (sirve para buscar subtítulos). */
    String guessPath() {
        return new File(Environment.getExternalStorageDirectory(), relPath + name).getAbsolutePath();
    }
}
