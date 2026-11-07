"""Recovery targets a verified terminal chain and never revokes newer work."""

import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock

from real_debrid_vault.errors import AppError
from real_debrid_vault.temporal.recovery import recover_terminal
from temporalio.client import WorkflowExecutionStatus as Status


class RecoveryTests(unittest.IsolatedAsyncioTestCase):
    async def test_running_execution_cannot_close_write_permission(self):
        repo = Mock()
        handle = SimpleNamespace(describe=AsyncMock(return_value=SimpleNamespace(status=Status.RUNNING)))
        client = SimpleNamespace(get_workflow_handle=Mock(return_value=handle))
        with self.assertRaises(AppError):
            await recover_terminal(client, repo, "running")
        repo.close_sync.assert_not_called()

    async def test_terminal_continuation_resolves_recorded_epoch(self):
        repo = Mock()
        event = SimpleNamespace(
            workflow_execution_continued_as_new_event_attributes=SimpleNamespace(
                new_execution_run_id="second"
            )
        )
        first = SimpleNamespace(
            describe=AsyncMock(return_value=SimpleNamespace(status=Status.CONTINUED_AS_NEW)),
            fetch_history=AsyncMock(return_value=SimpleNamespace(events=[event])),
        )
        last = SimpleNamespace(
            describe=AsyncMock(
                return_value=SimpleNamespace(status=Status.TERMINATED, memo_value=AsyncMock(return_value=42))
            )
        )
        client = SimpleNamespace(get_workflow_handle=Mock(side_effect=[first, last]))
        await recover_terminal(client, repo, "first")
        self.assertEqual(
            [c.kwargs["run_id"] for c in client.get_workflow_handle.call_args_list], ["first", "second"]
        )
        repo.close_sync.assert_called_once_with(42)

    async def test_execution_that_never_allocated_an_epoch_has_nothing_to_revoke(self):
        repo = Mock()
        handle = SimpleNamespace(
            describe=AsyncMock(
                return_value=SimpleNamespace(status=Status.FAILED, memo_value=AsyncMock(return_value=None))
            )
        )
        await recover_terminal(
            SimpleNamespace(get_workflow_handle=Mock(return_value=handle)), repo, "failed-before-allocation"
        )
        repo.close_sync.assert_not_called()
