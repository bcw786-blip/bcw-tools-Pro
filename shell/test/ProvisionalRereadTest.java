package __PACKAGE__;

import java.util.HashSet;
import java.util.Set;

/**
 * Regression test for v2.4.0 issue 1: an Urdu page read with
 * the standard engine while the better model was still
 * downloading stayed garbled for the whole session. Such a
 * page must be marked provisional and re-queued for re-reading
 * when the model is ready; feature-off, non-Arabic-script and
 * model-ready pages must stay final (no re-read loop, standard
 * fallback preserved).
 *
 * No test framework in this shell: plain main, exit 1 on
 * failure. Compile like build-apk.py does (substitute
 * __PACKAGE__, javac against android.jar + vendor jars), then
 * run this class on the JVM with android.jar on the classpath;
 * it only calls pure static helpers.
 */
public final class ProvisionalRereadTest {
    private static int failures = 0;

    private static void check(String name, boolean actual,
            boolean expected) {
        if (actual != expected) {
            failures++;
            System.out.println("FAIL " + name + ": expected "
                + expected + " got " + actual);
        } else {
            System.out.println("ok   " + name);
        }
    }

    public static void main(String[] args) {
        // provisionalFor(better, arabic, languageKnown, letters,
        //                modelReadyAtTry)
        check("urdu page during download is provisional",
            Ocr.provisionalFor(true, true, false, 500, false), true);
        check("known-urdu page during download is provisional",
            Ocr.provisionalFor(true, true, true, 500, false), true);
        check("known-urdu sparse page during download provisional",
            Ocr.provisionalFor(true, true, true, 5, false), true);
        check("feature off is final",
            Ocr.provisionalFor(false, true, true, 500, false), false);
        check("non-arabic page is final",
            Ocr.provisionalFor(true, false, true, 500, false), false);
        check("model ready is final (used or fallback)",
            Ocr.provisionalFor(true, true, true, 500, true), false);
        check("unknown-language cover, few letters, is final",
            Ocr.provisionalFor(true, true, false, 5, false), false);

        Set<Integer> needed = new HashSet<Integer>();
        Set<Integer> provisional = new HashSet<Integer>();
        needed.add(10);
        provisional.add(3);   // the screenshot's page 4
        provisional.add(4);
        int moved = DocReader.requeueProvisional(needed, provisional);
        check("requeue moves both provisional pages", moved == 2, true);
        check("requeued pages are needed again",
            needed.contains(3) && needed.contains(4)
                && needed.contains(10), true);
        check("provisional set cleared", provisional.isEmpty(), true);
        check("second requeue is a no-op",
            DocReader.requeueProvisional(needed, provisional) == 0,
            true);

        if (failures > 0) {
            System.out.println(failures + " FAILURE(S)");
            System.exit(1);
        }
        System.out.println("ALL TESTS PASSED");
    }
}
