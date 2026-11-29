import { useState } from "react";

export default function ChannelLogo({ src, className }: { src: string | null; className?: string }) {
  const [failed, setFailed] = useState(false);
  const showImage = !!src && !failed;
  const classes = ["channel-logo", showImage && "has-logo", className].filter(Boolean).join(" ");
  return (
    <span className={classes} aria-hidden="true">
      {showImage && (
        <img src={src} alt="" loading="lazy" referrerPolicy="no-referrer" onError={() => setFailed(true)} />
      )}
    </span>
  );
}
