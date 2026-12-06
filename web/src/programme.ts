import type { EpgProgramme, ScheduleDefaults } from "./types";

/** Record dialog values for a programme (spec SF-02): start now if it has begun, end at its end. */
export function programmeDefaults(p: EpgProgramme): ScheduleDefaults {
  const start = new Date(Math.max(Date.now(), new Date(p.start).getTime()));
  const durationMinutes = Math.max(1, Math.ceil((new Date(p.end).getTime() - start.getTime()) / 60_000));
  return { title: p.title, start, durationMinutes };
}
