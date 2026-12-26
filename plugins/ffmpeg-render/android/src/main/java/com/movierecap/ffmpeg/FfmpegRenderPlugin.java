package com.movierecap.ffmpeg;

import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import androidx.core.content.FileProvider;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.MediaInformation;
import com.arthenica.ffmpegkit.ReturnCode;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * On-device subtitle burning. Replaces the old FastAPI backend entirely:
 * no server, no API URL. Video bytes arrive in base64 chunks, render runs
 * in FFmpegKit (maintained fork, full-gpl: libass + libx264), output can be
 * saved to the gallery (Movies/MovieRecap) or shared.
 */
@CapacitorPlugin(name = "FfmpegRender")
public class FfmpegRenderPlugin extends Plugin {

    private static class Job {
        String status = "processing"; // processing | completed | failed
        int progress = 0;
        String outputPath;
        String error;
    }

    private static final Map<String, Job> JOBS = new ConcurrentHashMap<>();
    private static final Map<String, File> UPLOADS = new ConcurrentHashMap<>();

    private File workDir() {
        File base = getContext().getExternalFilesDir(null);
        if (base == null) base = getContext().getFilesDir();
        File dir = new File(base, "movie-recap");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static String safeExt(String name, String fallback) {
        if (name != null) {
            int dot = name.lastIndexOf('.');
            if (dot >= 0 && dot < name.length() - 1) {
                String ext = name.substring(dot).toLowerCase();
                if (ext.matches("\\.[a-z0-9]{2,5}")) return ext;
            }
        }
        return fallback;
    }

    @PluginMethod
    public void beginUpload(PluginCall call) {
        String name = call.getString("name", "video.mp4");
        String id = UUID.randomUUID().toString();
        File file = new File(workDir(), id + safeExt(name, ".mp4"));
        try {
            if (file.exists()) file.delete();
            file.createNewFile();
        } catch (Exception e) {
            call.reject("Cannot create file: " + e.getMessage());
            return;
        }
        UPLOADS.put(id, file);
        JSObject ret = new JSObject();
        ret.put("upload_id", id);
        call.resolve(ret);
    }

    @PluginMethod
    public void appendChunk(PluginCall call) {
        String id = call.getString("upload_id");
        String data = call.getString("data", "");
        File file = id == null ? null : UPLOADS.get(id);
        if (file == null) {
            call.reject("Unknown upload");
            return;
        }
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(Base64.getDecoder().decode(data));
        } catch (Exception e) {
            call.reject("Write failed: " + e.getMessage());
            return;
        }
        JSObject ret = new JSObject();
        ret.put("size", file.length());
        call.resolve(ret);
    }

    @PluginMethod
    public void finishUpload(PluginCall call) {
        String id = call.getString("upload_id");
        String name = call.getString("name", "video.mp4");
        File file = id == null ? null : UPLOADS.remove(id);
        if (file == null || !file.exists() || file.length() == 0) {
            call.reject("Upload incomplete");
            return;
        }
        JSObject ret = new JSObject();
        ret.put("success", true);
        ret.put("file_id", id);
        ret.put("filename", name);
        ret.put("path", file.getAbsolutePath());
        ret.put("size", file.length());
        call.resolve(ret);
    }

    @PluginMethod
    public void render(PluginCall call) {
        String videoPath = call.getString("video_path");
        String assContent = call.getString("ass_content", "");
        String quality = call.getString("quality", "medium");
        if (videoPath == null || !new File(videoPath).exists()) {
            call.reject("Video file not found on device. Please select the video again.");
            return;
        }
        if (assContent == null || assContent.trim().isEmpty()) {
            call.reject("Subtitle content is empty");
            return;
        }

        String jobId = UUID.randomUUID().toString();
        Job job = new Job();
        File output = new File(workDir(), jobId + "_output.mp4");
        job.outputPath = output.getAbsolutePath();
        JOBS.put(jobId, job);

        File assFile = new File(workDir(), jobId + ".ass");
        try (FileOutputStream out = new FileOutputStream(assFile)) {
            out.write(assContent.getBytes("UTF-8"));
        } catch (Exception e) {
            job.status = "failed";
            job.error = "Cannot write subtitle file: " + e.getMessage();
            call.reject(job.error);
            return;
        }

        double durationSec = 0;
        try {
            MediaInformation info = FFprobeKit.getMediaInformation(videoPath).getMediaInformation();
            if (info != null && info.getDuration() != null) {
                durationSec = Double.parseDouble(info.getDuration());
            }
        } catch (Exception ignored) {
        }
        final double totalSec = durationSec;

        // Quality presets: cap width, keep aspect ratio, even height for x264.
        String scale;
        String crf;
        String preset;
        if ("high".equals(quality)) {
            scale = "scale='min(1920,iw)':-2";
            crf = "18";
            preset = "medium";
        } else if ("low".equals(quality)) {
            scale = "scale='min(854,iw)':-2";
            crf = "28";
            preset = "veryfast";
        } else {
            scale = "scale='min(1280,iw)':-2";
            crf = "23";
            preset = "veryfast";
        }

        String assPath = assFile.getAbsolutePath()
                .replace("\\", "/").replace(":", "\\:").replace("'", "\\'");
        String filter = scale + ",ass='" + assPath + "':fontsdir=/system/fonts";

        String[] args = {
                "-y",
                "-i", videoPath,
                "-vf", filter,
                "-c:v", "libx264",
                "-crf", crf,
                "-preset", preset,
                "-pix_fmt", "yuv420p",
                "-c:a", "aac",
                "-b:a", "128k",
                "-movflags", "+faststart",
                output.getAbsolutePath()
        };

        FFmpegKit.executeWithArgumentsAsync(args, session -> {
            ReturnCode rc = session.getReturnCode();
            if (ReturnCode.isSuccess(rc) && output.exists() && output.length() > 0) {
                job.status = "completed";
                job.progress = 100;
            } else {
                job.status = "failed";
                String logs = session.getAllLogsAsString();
                if (logs != null && logs.length() > 800) {
                    logs = logs.substring(logs.length() - 800);
                }
                job.error = "FFmpeg render failed. " + (logs == null ? "" : logs);
            }
            assFile.delete();
        }, log -> {
        }, statistics -> {
            if (totalSec > 0) {
                double doneSec = statistics.getTime() / 1000.0;
                int pct = (int) Math.min(99, Math.max(1, (doneSec / totalSec) * 100));
                job.progress = pct;
            } else if (job.progress < 90) {
                job.progress += 1;
            }
        });

        JSObject ret = new JSObject();
        ret.put("success", true);
        ret.put("job_id", jobId);
        ret.put("message", "Render started on device");
        call.resolve(ret);
    }

    @PluginMethod
    public void getStatus(PluginCall call) {
        String jobId = call.getString("job_id");
        Job job = jobId == null ? null : JOBS.get(jobId);
        if (job == null) {
            call.reject("Job not found");
            return;
        }
        JSObject ret = new JSObject();
        ret.put("job_id", jobId);
        ret.put("status", job.status);
        ret.put("progress", job.progress);
        ret.put("output_path", job.outputPath);
        if (job.error != null) ret.put("error", job.error);
        call.resolve(ret);
    }

    /** Copy finished render into Movies/MovieRecap so it shows in Gallery. */
    @PluginMethod
    public void saveToGallery(PluginCall call) {
        String jobId = call.getString("job_id");
        Job job = jobId == null ? null : JOBS.get(jobId);
        if (job == null || !"completed".equals(job.status)) {
            call.reject("Video not ready yet");
            return;
        }
        File src = new File(job.outputPath);
        if (!src.exists()) {
            call.reject("Output file not found");
            return;
        }
        String displayName = "movie_recap_" + System.currentTimeMillis() + ".mp4";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Video.Media.DISPLAY_NAME, displayName);
                values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                values.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MovieRecap");
                values.put(MediaStore.Video.Media.IS_PENDING, 1);
                Uri uri = getContext().getContentResolver()
                        .insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new Exception("MediaStore insert failed");
                try (OutputStream out = getContext().getContentResolver().openOutputStream(uri);
                     FileInputStream in = new FileInputStream(src)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                values.clear();
                values.put(MediaStore.Video.Media.IS_PENDING, 0);
                getContext().getContentResolver().update(uri, values, null, null);
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("filename", displayName);
                ret.put("uri", uri.toString());
                call.resolve(ret);
            } else {
                // Pre-Android 10 fallback: keep app copy, report its path.
                JSObject ret = new JSObject();
                ret.put("success", true);
                ret.put("filename", src.getName());
                ret.put("uri", Uri.fromFile(src).toString());
                call.resolve(ret);
            }
        } catch (Exception e) {
            call.reject("Save failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void shareVideo(PluginCall call) {
        String jobId = call.getString("job_id");
        Job job = jobId == null ? null : JOBS.get(jobId);
        if (job == null || !"completed".equals(job.status)) {
            call.reject("Video not ready yet");
            return;
        }
        File src = new File(job.outputPath);
        try {
            String authority = getContext().getPackageName() + ".fileprovider";
            Uri uri = FileProvider.getUriForFile(getContext(), authority, src);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("video/mp4");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(intent, "Share video");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(chooser);
            JSObject ret = new JSObject();
            ret.put("success", true);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("Share failed: " + e.getMessage());
        }
    }

    @PluginMethod
    public void getVersion(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("version", "FFmpegKit (maintained fork, full-gpl) on-device");
        call.resolve(ret);
    }
}
