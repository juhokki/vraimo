import type { RecordingStatus, ScheduleStatus } from "../types";

export default function StatusBadge({ status }: { status: ScheduleStatus | RecordingStatus }) {
  return <span className={`badge badge-${status}`}>{status}</span>;
}
