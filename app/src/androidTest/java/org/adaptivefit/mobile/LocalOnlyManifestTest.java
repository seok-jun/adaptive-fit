package org.adaptivefit.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The installed app's merged manifest: no library telemetry upload path is registered, the ONNX Runtime
 * telemetry initializer stays removed, and ML Kit's on-device Korean recognizer is still registered and
 * still recognizes a synthetic blank image. This reads the package manager only; it is not a network trace.
 */
public final class LocalOnlyManifestTest extends Instrumentation {
    private static final String DISCOVERY = "com.google.android.datatransport.runtime.backends.TransportBackendDiscovery";
    private static final String TEXT_REGISTRAR =
            "com.google.firebase.components:com.google.mlkit.vision.text.internal.TextRegistrar";
    private String stage = "";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int status = Activity.RESULT_CANCELED;
        try {
            checkManifest();
            checkLocalRecognition();
            result.putString("stream", "PASS merged manifest: no DataTransport backend or ONNX telemetry; ML Kit OCR local");
            status = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "FAIL " + stage + "\n" + android.util.Log.getStackTraceString(failure));
        }
        finish(status, result);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @SuppressWarnings("deprecation")
    private void checkManifest() throws Exception {
        stage = "merged manifest components";
        PackageInfo info = getTargetContext().getPackageManager().getPackageInfo(getTargetContext().getPackageName(),
                PackageManager.GET_SERVICES | PackageManager.GET_PROVIDERS | PackageManager.GET_META_DATA
                        | PackageManager.GET_PERMISSIONS);
        boolean textRegistrar = false;
        for (ServiceInfo service : info.services == null ? new ServiceInfo[0] : info.services) {
            if (service.metaData == null) continue;
            for (String name : service.metaData.keySet()) {
                // The discovery service itself may stay; with no backend listed it has nothing to upload to.
                check(!name.startsWith("backend:"), service.name + " registers transport backend " + name);
                if (TEXT_REGISTRAR.equals(name)) textRegistrar = true;
            }
            if (DISCOVERY.equals(service.name)) check(service.metaData.isEmpty(), "transport discovery metadata");
        }
        check(textRegistrar, "ML Kit text recognition registrar removed");
        boolean mlKitInit = false;
        for (ProviderInfo provider : info.providers == null ? new ProviderInfo[0] : info.providers) {
            check(!"ai.onnxruntime.TelemetryInitializer".equals(provider.name), "ONNX telemetry initializer is back");
            if ("com.google.mlkit.common.internal.MlKitInitProvider".equals(provider.name)) mlKitInit = true;
        }
        check(mlKitInit, "ML Kit initialisation removed");
        Set<String> permissions = new HashSet<>(Arrays.asList(info.requestedPermissions == null ? new String[0]
                : info.requestedPermissions));
        check(permissions.contains("android.permission.INTERNET"), "coaching connection permission missing");
        check(!permissions.contains("android.permission.ACCESS_NETWORK_STATE"), "network state permission is back");
    }

    private void checkLocalRecognition() throws Exception {
        stage = "on-device Korean recognition without a telemetry backend";
        Bitmap blank = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        blank.eraseColor(Color.WHITE);
        TextRecognizer recognizer = TextRecognition.getClient(new KoreanTextRecognizerOptions.Builder().build());
        try {
            Text text = Tasks.await(recognizer.process(InputImage.fromBitmap(blank, 0)), 30, TimeUnit.SECONDS);
            check(text != null && text.getText().trim().isEmpty(), "blank synthetic image produced text");
        } finally {
            recognizer.close();
        }
    }
}
