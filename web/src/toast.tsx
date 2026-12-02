import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from "react";

const TOAST_MS = 2500;

type ShowToast = (message: string) => void;

const ToastContext = createContext<ShowToast>(() => {});

/** Short confirmation after an action (e.g. "Schedule saved"). One at a time: a new one replaces the current. */
export function ToastProvider({ children }: { children: ReactNode }) {
  const [toast, setToast] = useState<{ message: string; key: number } | null>(null);
  const show = useCallback<ShowToast>((message) => setToast({ message, key: Date.now() }), []);

  useEffect(() => {
    if (!toast) return;
    const id = setTimeout(() => setToast(null), TOAST_MS);
    return () => clearTimeout(id);
  }, [toast]);

  return (
    <ToastContext.Provider value={show}>
      {children}
      <div className="toast-region" role="status" aria-live="polite">
        {toast && (
          <div key={toast.key} className="toast">
            {toast.message}
          </div>
        )}
      </div>
    </ToastContext.Provider>
  );
}

export const useToast = () => useContext(ToastContext);
