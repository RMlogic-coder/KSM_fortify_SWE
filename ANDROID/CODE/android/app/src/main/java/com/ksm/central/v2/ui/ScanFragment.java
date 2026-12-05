package com.ksm.central.v2.ui;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.fragment.app.Fragment;

import com.ksm.central.v2.KsmApp;
import com.ksm.central.v2.core.ScanImage;
import com.ksm.central.v2.core.ScanSession;
import com.ksm.central.v2.util.KLog;

import java.io.File;
import java.util.Locale;

/** Phase A12: the SCREEN SCAN tab. Picks an image (gallery, camera, share sheet), shows the preview, draws what {@link ScanSession} (tested in core/) holds. The session lives in {@link KsmApp}. */
public class ScanFragment extends Fragment implements ScanSession.Listener {
    static final String NO_KEY = "GEMINI_API_KEY is not set. Add it in the SETTINGS tab.";
    private Button gallery;
    private Button camera;
    private Button run;
    private EditText question;
    private TextView status;
    private TextView meta;
    private TextView result;
    private ImageView preview;
    private boolean preparing;
    private String notice = "";
    private File cameraFile;
    private ActivityResultLauncher<String> pickImage;
    private ActivityResultLauncher<Uri> takePicture;

    @Override
    public void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        pickImage = registerForActivityResult(new ActivityResultContracts.GetContent(), new androidx.activity.result.ActivityResultCallback<Uri>() {
            @Override
            public void onActivityResult(Uri uri) {
                if (uri != null) {
                    load(uri, "gallery", null);
                }
            }
        });
        takePicture = registerForActivityResult(new ActivityResultContracts.TakePicture(), new androidx.activity.result.ActivityResultCallback<Boolean>() {
            @Override
            public void onActivityResult(Boolean ok) {
                if (Boolean.TRUE.equals(ok) && cameraFile != null && cameraFile.exists()) {
                    load(Uri.fromFile(cameraFile), "camera", cameraFile);
                }
            }
        });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        View v = inflater.inflate(com.ksm.central.v2.R.layout.fragment_scan, container, false);
        gallery = v.findViewById(com.ksm.central.v2.R.id.scanGallery);
        camera = v.findViewById(com.ksm.central.v2.R.id.scanCamera);
        run = v.findViewById(com.ksm.central.v2.R.id.scanRun);
        question = v.findViewById(com.ksm.central.v2.R.id.scanQuestion);
        status = v.findViewById(com.ksm.central.v2.R.id.scanStatus);
        meta = v.findViewById(com.ksm.central.v2.R.id.scanMeta);
        result = v.findViewById(com.ksm.central.v2.R.id.scanResult);
        preview = v.findViewById(com.ksm.central.v2.R.id.scanPreview);
        gallery.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                pickImage.launch("image/*");
            }
        });
        camera.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                File dir = new File(requireContext().getCacheDir(), "scan");
                dir.mkdirs();
                cameraFile = new File(dir, "camera.jpg");
                takePicture.launch(FileProvider.getUriForFile(requireContext(), requireContext().getPackageName() + ".fileprovider", cameraFile));
            }
        });
        run.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                ScanSession s = KsmApp.get().scan;
                if (s == null) {
                    return;
                }
                if (s.image() == null) {
                    notice = "Choose an image first (GALLERY, CAMERA or the share sheet).";
                } else if (!s.available()) {
                    notice = NO_KEY;
                } else if (!s.start(question.getText().toString())) {
                    notice = "A scan is already running.";
                }
                refresh();
            }
        });
        return v;
    }

    @Override
    public void onStart() {
        super.onStart();
        ScanSession s = KsmApp.get().scan;
        if (s != null) {
            s.addListener(this);
        }
        takePendingShare();
        refresh();
    }

    @Override
    public void onStop() {
        ScanSession s = KsmApp.get().scan;
        if (s != null) {
            s.removeListener(this);
        }
        super.onStop();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden) {
            takePendingShare();
            refresh();
        }
    }

    /** An image shared to the app is waiting in {@link KsmApp#pendingScanUri}. */
    void takePendingShare() {
        Uri u = KsmApp.get().pendingScanUri;
        if (u != null) {
            KsmApp.get().pendingScanUri = null;
            load(u, "share", null);
        }
    }

    private void load(final Uri uri, final String source, final File tempToDelete) {
        final KsmApp app = KsmApp.get();
        final ScanSession s = app.scan;
        if (s == null) {
            return;
        }
        preparing = true;
        notice = "Preparing the image...";
        refresh();
        final ContentResolver cr = requireContext().getApplicationContext().getContentResolver();
        app.scanIo.execute(new Runnable() {
            @Override
            public void run() {
                String msg = "";
                try {
                    int w = Math.max(320, app.settings.getInt("SCREEN_MAX_WIDTH"));
                    int q = Math.min(100, Math.max(10, app.settings.getInt("SCREEN_JPEG_QUALITY")));
                    ScanImage img = ImagePrep.prepare(cr, uri, w, q, source);
                    if (!s.setImage(img)) {
                        msg = "A scan is running; try again when it is done.";
                    }
                } catch (Exception e) {
                    KLog.e("Scan", "Could not prepare the image", e);
                    msg = "Could not read that image: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                } finally {
                    if (tempToDelete != null) {
                        tempToDelete.delete();
                    }
                }
                final String m = msg;
                View v = getView();
                if (v != null) {
                    v.post(new Runnable() {
                        @Override
                        public void run() {
                            preparing = false;
                            notice = m;
                            refresh();
                        }
                    });
                }
            }
        });
    }

    @Override
    public void onScanChanged() {
        View v = getView();
        if (v != null) {
            v.post(new Runnable() {
                @Override
                public void run() {
                    refresh();
                }
            });
        }
    }

    private void refresh() {
        if (run == null) {
            return;
        }
        ScanSession s = KsmApp.get().scan;
        if (s == null) {
            status.setText("Screen scan is not available (prompt templates could not be loaded).");
            run.setEnabled(false);
            gallery.setEnabled(false);
            camera.setEnabled(false);
            return;
        }
        boolean busy = s.isRunning();
        ScanImage img = s.image();
        gallery.setEnabled(!busy && !preparing);
        camera.setEnabled(!busy && !preparing);
        run.setEnabled(!busy && !preparing && img != null && s.available());
        run.setText(busy ? "ANALYZING..." : "SCAN IMAGE");
        if (img != null) {
            Bitmap b = BitmapFactory.decodeByteArray(img.preview, 0, img.preview.length);
            if (b != null) {
                preview.setImageBitmap(b);
                preview.setVisibility(View.VISIBLE);
            }
        }
        if (busy) {
            status.setText("Working: " + s.stage() + "...");
        } else if (!s.error().isEmpty()) {
            status.setText("Scan failed: " + s.error());
        } else if (!notice.isEmpty()) {
            status.setText(notice);
        } else if (!s.available()) {
            status.setText("Screen Scan unavailable: " + NO_KEY);
        } else if (s.meta() != null) {
            status.setText(String.format(Locale.US, "Done in %.2fs.", s.meta().apiSeconds));
        } else {
            status.setText(img == null ? "Choose an image to scan." : "Image ready: add a question if you like, then SCAN IMAGE.");
        }
        if (img != null) {
            meta.setText("Image (" + img.source + "): " + img.origWidth + "x" + img.origHeight + "  ->  sent " + img.sentWidth + "x"
                    + img.sentHeight + " (" + String.format(Locale.US, "%.1f", img.jpeg.length / 1024.0) + " KB)"
                    + (s.meta() != null ? "\nModel: " + s.meta().model + " | AI: " + s.meta().apiSeconds + "s" : ""));
        }
        if (!s.text().isEmpty()) {
            result.setText(s.text());
        }
    }
}
