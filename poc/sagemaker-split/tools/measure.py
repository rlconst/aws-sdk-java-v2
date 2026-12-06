"""Measures the proof of concept's jars after a build: compressed and extracted size, class count.

Usage: python measure.py [published sagemaker jar]   (prints a Markdown table, largest first)
"""
import glob
import os
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def measure(path):
    with zipfile.ZipFile(path) as z:
        infos = [i for i in z.infolist() if not i.is_dir()]
        classes = sum(1 for i in infos if i.filename.endswith(".class"))
        return os.path.getsize(path), sum(i.file_size for i in infos), classes


def main():
    rows = []
    for path in glob.glob(os.path.join(ROOT, "**", "target", "sagemaker-*.jar"), recursive=True):
        if os.path.basename(path).startswith("sagemaker-split"):
            continue  # the verify module's own jar
        rows.append((os.path.basename(path).rsplit("-2.", 1)[0],) + measure(path))
    rows.sort(key=lambda r: -r[2])
    print("| Jar | Compressed MB | Extracted MB | Classes |")
    print("| --- | ---: | ---: | ---: |")
    if len(sys.argv) > 1:
        c, e, n = measure(sys.argv[1])
        print(f"| `{os.path.basename(sys.argv[1])}` (published) | {c / 1e6:.1f} | {e / 1e6:.1f} | {n} |")
    for name, c, e, n in rows:
        print(f"| `{name}` | {c / 1e6:.1f} | {e / 1e6:.1f} | {n} |")
    print(f"| all {len(rows)} jars | {sum(r[1] for r in rows) / 1e6:.1f} | {sum(r[2] for r in rows) / 1e6:.1f} | {sum(r[3] for r in rows)} |")


if __name__ == "__main__":
    main()
