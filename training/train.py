"""
Train a gameplay-specific detector for Match Coach and export it to ONNX.

Classes (keep this order):  0 = enemy   1 = head

Dataset layout (YOLO format, label with e.g. Label Studio / CVAT / Roboflow):
    dataset/
      images/train/*.jpg   images/val/*.jpg
      labels/train/*.txt   labels/val/*.txt     # "cls cx cy w h" normalised, one line per box

Usage (PC or Google Colab with a GPU):
    pip install ultralytics onnx onnxslim
    python train.py --data dataset --epochs 120 --imgsz 960

Copy the resulting best.onnx to your phone and import it in Match Coach > Models.
"""
import argparse
import pathlib

from ultralytics import YOLO

p = argparse.ArgumentParser()
p.add_argument("--data", default="dataset")
p.add_argument("--epochs", type=int, default=120)
p.add_argument("--imgsz", type=int, default=960, help="larger = better for distant players, slower on phone")
p.add_argument("--model", default="yolov8s.pt", help="yolov8n.pt is faster, yolov8s.pt more accurate")
a = p.parse_args()

root = pathlib.Path(a.data).resolve()
yaml = root / "data.yaml"
yaml.write_text(
    f"path: {root}\ntrain: images/train\nval: images/val\nnames:\n  0: enemy\n  1: head\n"
)

model = YOLO(a.model)
model.train(
    data=str(yaml), epochs=a.epochs, imgsz=a.imgsz, batch=-1,
    # Small-object friendly augmentation; no flips that would mirror the HUD meaningfully.
    mosaic=1.0, scale=0.6, degrees=0.0, fliplr=0.5, close_mosaic=15,
)
metrics = model.val()
print("mAP50-95:", metrics.box.map, " mAP50:", metrics.box.map50)
for i, name in model.names.items():
    print(f"  {name}: AP50 = {metrics.box.ap50[i]:.3f}")

out = model.export(format="onnx", imgsz=a.imgsz, opset=12, simplify=True)
print("Exported:", out)
