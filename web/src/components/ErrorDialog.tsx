import { useEffect } from "react";

interface Props {
  title: string;
  message: string;
  onClose: () => void;
  onRetry?: () => void;
}

export default function ErrorDialog({ title, message, onClose, onRetry }: Props) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    document.addEventListener("keydown", onKey);
    document.body.classList.add("no-scroll");
    return () => {
      document.removeEventListener("keydown", onKey);
      document.body.classList.remove("no-scroll");
    };
  }, [onClose]);

  return (
    <div className="dialog-backdrop" onClick={onClose}>
      <div
        className="dialog"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby="error-title"
        aria-describedby="error-message"
        onClick={(e) => e.stopPropagation()}
      >
        <h2 id="error-title">{title}</h2>
        <p id="error-message" className="muted dialog-message">
          {message}
        </p>
        <div className="dialog-actions">
          <button type="button" className="btn" onClick={onClose} autoFocus={!onRetry}>
            Close
          </button>
          {onRetry && (
            <button
              type="button"
              className="btn btn-primary"
              autoFocus
              onClick={() => {
                onClose();
                onRetry();
              }}
            >
              Try again
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
