import json
import unittest
from unittest.mock import patch

import project_sync


def project():
    return {"user": {"projectV2": {"id": "project", "fields": {"nodes": [
        {"id": "status-field", "name": "Status", "options": [
            {"id": "backlog", "name": "Backlog"},
            {"id": "review", "name": "In review"},
        ]}
    ]}}}}


def content(kind="issue", state="OPEN", draft=False, items=None, next_cursor=None):
    node = {
        "__typename": "Issue" if kind == "issue" else "PullRequest",
        "projectItems": {
            "nodes": items or [],
            "pageInfo": {"hasNextPage": next_cursor is not None, "endCursor": next_cursor},
        },
    }
    if kind == "issue":
        node["issueState"] = state
    else:
        node.update(prState=state, isDraft=draft)
    return {"node": node}


def item(status=None, project_id="project"):
    return {"id": "item", "project": {"id": project_id},
            "fieldValueByName": {"name": status} if status else None}


class ProjectSyncTest(unittest.TestCase):
    def test_shouldCreateAndSetBacklogWhenIssueIsNotInProject(self):
        responses = [project(), content(), {"addProjectV2ItemById": {"item": {"id": "item"}}},
                     content(items=[item()]), {"updateProjectV2ItemFieldValue": {}}]
        with patch.object(project_sync, "graphql", side_effect=responses) as api:
            self.assertEqual("Estado actualizado: Backlog", project_sync.sync("issue", "owner", 2, "issue"))
        self.assertEqual("backlog", api.call_args_list[-1].args[1]["option"])

    def test_shouldPreserveExistingStatusWhenIssueAlreadyInProject(self):
        with patch.object(project_sync, "graphql", side_effect=[project(), content(items=[item("Ready")])]) as api:
            self.assertEqual("El estado existente se conserva", project_sync.sync("issue", "owner", 2, "issue"))
        self.assertEqual(2, api.call_count)

    def test_shouldSetReviewWhenPullRequestIsReady(self):
        responses = [project(), content("pr", items=[item("Backlog")]),
                     {"updateProjectV2ItemFieldValue": {}}]
        with patch.object(project_sync, "graphql", side_effect=responses) as api:
            self.assertEqual("Estado actualizado: In review", project_sync.sync("pr", "owner", 2, "pr"))
        self.assertEqual("review", api.call_args_list[-1].args[1]["option"])

    def test_shouldAddAndSetReviewWhenReadyPullRequestIsNew(self):
        responses = [project(), content("pr"), {"addProjectV2ItemById": {"item": {"id": "item"}}},
                     content("pr", items=[item()]), {"updateProjectV2ItemFieldValue": {}}]
        with patch.object(project_sync, "graphql", side_effect=responses) as api:
            self.assertEqual("Estado actualizado: In review", project_sync.sync("pr", "owner", 2, "pr"))
        self.assertEqual("review", api.call_args_list[-1].args[1]["option"])

    def test_shouldSkipWriteWhenPullRequestIsAlreadyInReview(self):
        with patch.object(project_sync, "graphql", side_effect=[project(), content("pr", items=[item("In review")])]) as api:
            self.assertEqual("El estado existente se conserva", project_sync.sync("pr", "owner", 2, "pr"))
        self.assertEqual(2, api.call_count)

    def test_shouldSkipWhenPullRequestIsDraftOrClosed(self):
        for node in (content("pr", draft=True), content("pr", state="MERGED"),
                     content("issue", state="CLOSED")):
            kind = "issue" if node["node"]["__typename"] == "Issue" else "pr"
            with self.subTest(node=node), patch.object(project_sync, "graphql", side_effect=[project(), node]) as api:
                self.assertIn("no se modifica", project_sync.sync(kind, "owner", 2, "content"))
                self.assertEqual(2, api.call_count)

    def test_shouldFindExistingItemWhenItIsOnNextPage(self):
        responses = [project(), content(items=[item(project_id="other")], next_cursor="cursor"),
                     content(items=[item("Ready")])]
        with patch.object(project_sync, "graphql", side_effect=responses) as api:
            project_sync.sync("issue", "owner", 2, "issue")
        self.assertEqual("cursor", api.call_args_list[-1].args[1]["cursor"])
        self.assertEqual(3, api.call_count)

    def test_shouldReuseExistingItemWhenAutoAddWinsRace(self):
        duplicate = project_sync.GraphQLError([{"type": "UNPROCESSABLE", "message":
                                                "Content already exists in this project"}])
        responses = [project(), content(), duplicate, content(items=[item("Ready")])]
        with patch.object(project_sync, "graphql", side_effect=responses) as api:
            self.assertEqual("El estado existente se conserva", project_sync.sync("issue", "owner", 2, "issue"))
        self.assertEqual(4, api.call_count)

    def test_shouldFailWhenAddReturnsAnotherError(self):
        forbidden = project_sync.GraphQLError([{"type": "FORBIDDEN", "message": "Forbidden"}])
        with patch.object(project_sync, "graphql", side_effect=[project(), content(), forbidden]):
            with self.assertRaises(project_sync.GraphQLError):
                project_sync.sync("issue", "owner", 2, "issue")

    def test_shouldStopWhenIssueClosesDuringAdd(self):
        responses = [project(), content(), {"addProjectV2ItemById": {"item": {"id": "item"}}},
                     content(state="CLOSED")]
        with patch.object(project_sync, "graphql", side_effect=responses) as api:
            self.assertIn("no se modifica", project_sync.sync("issue", "owner", 2, "issue"))
        self.assertEqual(4, api.call_count)

    def test_shouldFailWhenProjectOrStatusOptionIsMissing(self):
        for response in ({"user": None}, {"user": {"projectV2": {"id": "p", "fields": {"nodes": []}}}}):
            with self.subTest(response=response), patch.object(project_sync, "graphql", return_value=response):
                with self.assertRaises(RuntimeError):
                    project_sync.project_config("owner", 2, "Backlog")
        with patch.object(project_sync, "graphql", return_value=project()):
            with self.assertRaises(RuntimeError):
                project_sync.project_config("owner", 2, "Missing")

    def test_shouldSendTypedVariablesWithoutPuttingTokenInCommand(self):
        completed = unittest.mock.Mock(returncode=0, stdout=json.dumps({"data": {"ok": True}}))
        with patch.object(project_sync.subprocess, "run", return_value=completed) as run:
            self.assertEqual({"ok": True}, project_sync.graphql("query", {"number": 2}))
        self.assertEqual(["gh", "api", "graphql", "--input", "-"], run.call_args.args[0])
        self.assertEqual(2, json.loads(run.call_args.kwargs["input"])["variables"]["number"])

    def test_shouldExposeGraphQLErrorsWhenCommandFails(self):
        response = {"errors": [{"type": "FORBIDDEN", "message": "Forbidden"}]}
        completed = unittest.mock.Mock(returncode=1, stdout=json.dumps(response))
        with patch.object(project_sync.subprocess, "run", return_value=completed):
            with self.assertRaisesRegex(project_sync.GraphQLError, "Forbidden"):
                project_sync.graphql("mutation", {})

    def test_shouldFailWhenPaginationCannotAdvance(self):
        first = content(next_cursor="cursor")
        second = content(next_cursor="cursor")
        with patch.object(project_sync, "graphql", side_effect=[first, second]):
            with self.assertRaisesRegex(RuntimeError, "paginación"):
                project_sync.locate_item("issue", "project", "issue")

    def test_shouldFailWithoutSecret(self):
        env = {"CONTENT_KIND": "issue", "PROJECT_OWNER": "owner", "PROJECT_NUMBER": "2", "CONTENT_ID": "id"}
        with patch.dict(project_sync.os.environ, env, clear=True):
            with self.assertRaisesRegex(RuntimeError, "PROJECT_TOKEN"):
                project_sync.main()


if __name__ == "__main__":
    unittest.main()
