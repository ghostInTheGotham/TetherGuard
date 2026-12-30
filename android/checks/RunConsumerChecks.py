"""Host JVM checks using synthetic fixtures. Requires javac/java; no device keys."""
from pathlib import Path
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent / "app/src/main/java/dev/smarthotspot/lab"
CHECKS = (
    "MultiDeviceChecks", "SessionEnrollmentChecks", "SessionEnrollmentWorkerChecks",
    "SessionReviewChecks", "ConsumerRecommendationChecks", "LiveSessionChecks",
)

def main():
    javac, java = shutil.which("javac"), shutil.which("java")
    if not javac or not java:
        raise SystemExit("JDK javac and java must be on PATH.")
    sources = sorted(SOURCE.glob("*.java")) + [HERE / (name + ".java") for name in CHECKS]
    if not sources or not all(p.is_file() for p in sources):
        raise SystemExit("Expected source files missing. Run from the prepared repository.")
    with tempfile.TemporaryDirectory(prefix="tg-consumer-jvm-") as out:
        subprocess.run([javac, "-encoding", "UTF-8", "-d", out, *map(str, sources)], check=True)
        for name in CHECKS:
            subprocess.run([java, "-cp", out, "dev.smarthotspot.lab." + name], check=True)
    print("PASS: all six selected consumer JVM check suites completed.")

if __name__ == "__main__":
    main()
