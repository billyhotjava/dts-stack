import com.yuzhi.dts.platform.service.modeling.ModelingSqlReadSetGuard;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Developer-only compatibility check using the platform's real SQL authorization parser. */
public class CheckModelSql {
    public static void main(String[] args) throws Exception {
        int failures = 0;
        for (String name : args) {
            try {
                ModelingSqlReadSetGuard.requireDeclared(Files.readString(Path.of(name)), List.of());
                System.out.println("PASS " + Path.of(name).getFileName());
            } catch (RuntimeException failure) {
                failures++;
                System.out.println("FAIL " + Path.of(name).getFileName() + ": " + failure.getMessage());
            }
        }
        if (failures > 0) throw new AssertionError("SQL policy failures: " + failures);
    }
}
