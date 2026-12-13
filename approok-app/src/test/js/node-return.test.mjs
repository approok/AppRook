import assert from 'node:assert/strict';
import test from 'node:test';

import * as nodes from '../../../resources/com/approok/app/management-ui/node-presentation.js';

const rows = [{ nodeId: 'panel-node' }, { nodeId: 'details-node' }];
const visible = rows.map(row => row.nodeId);
const step = { nodeId: 'details-node', panelNodeId: 'panel-node' };

test('returning from another node restores the open panel and focuses the details trigger', () => {
  assert.deepEqual(nodes.resolveNodeReturn(step, rows, visible), {
    panelNodeId: 'panel-node', focusNodeId: 'details-node',
  });
  assert.deepEqual(nodes.resolveNodeReturn(step, rows, ['details-node']), {
    panelNodeId: 'panel-node', focusNodeId: 'details-node',
  });
});

test('returning from a node keeps the panel closed when the selection is gone', () => {
  assert.deepEqual(nodes.resolveNodeReturn(step, rows.slice(1), ['details-node']), {
    panelNodeId: null, focusNodeId: 'details-node',
  });
});

test('returning to a missing details trigger falls back to the list with the panel closed', () => {
  assert.deepEqual(nodes.resolveNodeReturn(step, rows, ['panel-node']), {
    panelNodeId: null, focusNodeId: null,
  });
});
