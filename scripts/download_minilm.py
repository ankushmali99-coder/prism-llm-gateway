"""Download all-MiniLM-L6-v2 into models/minilm (gitignored)."""

import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "models" / "minilm"
FILES = {
    "tokenizer.json": "https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2/resolve/main/tokenizer.json",
    "model.onnx": "https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2/resolve/main/onnx/model.onnx",
}


def main():
    ROOT.mkdir(parents=True, exist_ok=True)
    for name, url in FILES.items():
        target = ROOT / name
        if target.is_file() and target.stat().st_size > 0:
            print(f"exists {target}")
            continue
        print(f"download {name}")
        request = urllib.request.Request(url, headers={"User-Agent": "prism-llm-gateway"})
        with urllib.request.urlopen(request, timeout=120) as response, target.open("wb") as out:
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                out.write(chunk)
        print(f"wrote {target} ({target.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
