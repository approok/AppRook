// Each history series shares its CSS color with the corresponding metric key.
export const resourceMetrics = {
  JVM_CPU: ['Process CPU', '%', '--series-1'],
  HEAP_USED: ['Heap used', 'B', '--series-1'],
  HEAP_COMMITTED: ['Heap committed', 'B', '--series-2'],
  HEAP_MAX: ['Heap max', 'B', '--series-3'],
  ENV_CPU: ['Environment CPU', '%', '--series-1'],
  RAM_USED: ['RAM used', 'B', '--series-1'],
  RAM_TOTAL: ['RAM total', 'B', '--series-2'],
  GC_COUNT: ['GC pauses', 'count', '--series-1'],
  GC_TOTAL: ['Total pause time', 'ms', '--series-1'],
  GC_LONGEST: ['Longest pause', 'ms', '--series-2'],
};
