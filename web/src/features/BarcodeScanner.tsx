import { useEffect, useRef, useState } from 'react';
import { useI18n } from '../i18n/I18nContext';

interface DetectedBarcode {
  rawValue: string;
}

interface BarcodeDetectorLike {
  detect(source: CanvasImageSource): Promise<DetectedBarcode[]>;
}

type DetectorCtor = new (options?: { formats?: string[] }) => BarcodeDetectorLike;

/**
 * Camera barcode scanner: uses the browser's built-in BarcodeDetector (Android Chrome) and falls back to the
 * ZXing library elsewhere (loaded only when needed). Calls onCode once with the first code read.
 */
export function BarcodeScanner({ onCode, onClose }: { onCode: (code: string) => void; onClose: () => void }) {
  const { t } = useI18n();
  const video = useRef<HTMLVideoElement>(null);
  const [failed, setFailed] = useState(false);
  const [manual, setManual] = useState('');

  useEffect(() => {
    let stopped = false;
    let stream: MediaStream | null = null;
    let stopZxing: (() => void) | null = null;
    const finish = (code: string) => {
      if (stopped) return;
      stopped = true;
      onCode(code.trim());
    };

    async function run() {
      const Detector = (window as unknown as { BarcodeDetector?: DetectorCtor }).BarcodeDetector;
      if (!navigator.mediaDevices?.getUserMedia) throw new Error('no camera');
      if (Detector) {
        stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } });
        const el = video.current!;
        el.srcObject = stream;
        await el.play();
        const detector = new Detector({ formats: ['ean_13', 'ean_8', 'upc_a', 'upc_e', 'code_128', 'code_39', 'qr_code'] });
        const tick = async () => {
          if (stopped) return;
          try {
            const codes = await detector.detect(el);
            if (codes[0]?.rawValue) return finish(codes[0].rawValue);
          } catch {
            /* frame not ready */
          }
          window.setTimeout(() => void tick(), 250);
        };
        void tick();
      } else {
        const { BrowserMultiFormatReader } = await import('@zxing/browser');
        const reader = new BrowserMultiFormatReader();
        const controls = await reader.decodeFromVideoDevice(undefined, video.current!, (result) => {
          if (result) finish(result.getText());
        });
        stopZxing = () => controls.stop();
      }
    }

    run().catch(() => setFailed(true));
    return () => {
      stopped = true;
      stream?.getTracks().forEach((track) => track.stop());
      stopZxing?.();
    };
  }, [onCode]);

  return (
    <div className="scanner card" role="dialog" aria-label={t('barcode.scan')}>
      {!failed && <p>{t('barcode.point')}</p>}
      {!failed && <video ref={video} muted playsInline className="scanner-video" />}
      {failed && <p className="alert info">{t('barcode.unsupported')}</p>}
      <form className="inline-form" onSubmit={(e) => { e.preventDefault(); if (manual.trim()) onCode(manual.trim()); }}>
        <label htmlFor="barcode-manual" className="visually-hidden">{t('barcode.field')}</label>
        <input id="barcode-manual" inputMode="numeric" placeholder={t('barcode.field')} value={manual}
          onChange={(e) => setManual(e.target.value)} />
        <button type="submit">OK</button>
        <button type="button" onClick={onClose}>{t('barcode.close')}</button>
      </form>
    </div>
  );
}
