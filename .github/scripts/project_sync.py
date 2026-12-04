#!/usr/bin/env python3
"""Sincroniza una issue o un PR con el proyecto personal mediante GraphQL."""

import json
import os
import subprocess
import sys


PROJECT_QUERY = """
query($owner: String!, $number: Int!) {
  user(login: $owner) {
    projectV2(number: $number) {
      id
      fields(first: 100) {
        nodes {
          ... on ProjectV2SingleSelectField { id name options { id name } }
        }
      }
    }
  }
}
"""

CONTENT_QUERY = """
query($content: ID!, $cursor: String) {
  node(id: $content) {
    __typename
    ... on Issue {
      issueState: state
      projectItems(first: 100, after: $cursor) {
        nodes {
          id project { id }
          fieldValueByName(name: "Status") {
            ... on ProjectV2ItemFieldSingleSelectValue { name }
          }
        }
        pageInfo { hasNextPage endCursor }
      }
    }
    ... on PullRequest {
      prState: state
      isDraft
      projectItems(first: 100, after: $cursor) {
        nodes {
          id project { id }
          fieldValueByName(name: "Status") {
            ... on ProjectV2ItemFieldSingleSelectValue { name }
          }
        }
        pageInfo { hasNextPage endCursor }
      }
    }
  }
}
"""

ADD_MUTATION = """
mutation($project: ID!, $content: ID!) {
  addProjectV2ItemById(input: {projectId: $project, contentId: $content}) {
    item { id }
  }
}
"""

STATUS_MUTATION = """
mutation($project: ID!, $item: ID!, $field: ID!, $option: String!) {
  updateProjectV2ItemFieldValue(input: {
    projectId: $project, itemId: $item, fieldId: $field,
    value: {singleSelectOptionId: $option}
  }) { projectV2Item { id } }
}
"""


class GraphQLError(RuntimeError):
    def __init__(self, errors):
        self.errors = errors
        super().__init__("; ".join(error.get("message", "Error de GraphQL") for error in errors))


def graphql(query, variables):
    result = subprocess.run(
        ["gh", "api", "graphql", "--input", "-"],
        input=json.dumps({"query": query, "variables": variables}),
        text=True,
        capture_output=True,
        check=False,
    )
    try:
        response = json.loads(result.stdout)
    except json.JSONDecodeError as error:
        raise RuntimeError("No se pudo consultar la API de GitHub") from error
    if response.get("errors"):
        raise GraphQLError(response["errors"])
    if result.returncode != 0 or not isinstance(response.get("data"), dict):
        raise RuntimeError("La consulta de GitHub no devolvió datos válidos")
    return response["data"]


def project_config(owner, number, desired_status):
    response = graphql(PROJECT_QUERY, {"owner": owner, "number": number})
    project = (response.get("user") or {}).get("projectV2")
    if not project:
        raise RuntimeError("No se encontró el proyecto o el token no tiene acceso")
    fields = [field for field in project["fields"]["nodes"] if field.get("name") == "Status"]
    if len(fields) != 1:
        raise RuntimeError("No se encontró un único campo Status de selección")
    options = [option for option in fields[0]["options"] if option["name"] == desired_status]
    if len(options) != 1:
        raise RuntimeError(f"No se encontró una única opción de Status: {desired_status}")
    return project["id"], fields[0]["id"], options[0]["id"]


def locate_item(content_id, project_id, kind):
    cursor = None
    while True:
        node = graphql(CONTENT_QUERY, {"content": content_id, "cursor": cursor}).get("node")
        expected = "Issue" if kind == "issue" else "PullRequest"
        if not node or node.get("__typename") != expected:
            raise RuntimeError(f"No se encontró el elemento esperado: {expected}")
        if kind == "issue" and node["issueState"] != "OPEN":
            return False, None
        if kind == "pr" and (node["prState"] != "OPEN" or node["isDraft"]):
            return False, None
        items = node["projectItems"]
        for item in items["nodes"]:
            if item["project"]["id"] == project_id:
                return True, item
        page = items["pageInfo"]
        if not page["hasNextPage"]:
            return True, None
        if not page["endCursor"] or page["endCursor"] == cursor:
            raise RuntimeError("No se pudo avanzar en la paginación de proyectos")
        cursor = page["endCursor"]


def is_duplicate(error):
    return bool(error.errors) and all(
        entry.get("type") == "UNPROCESSABLE"
        and entry.get("message") == "Content already exists in this project"
        for entry in error.errors
    )


def sync(kind, owner, number, content_id):
    desired_status = "Backlog" if kind == "issue" else "In review"
    project_id, field_id, option_id = project_config(owner, number, desired_status)
    eligible, item = locate_item(content_id, project_id, kind)
    if not eligible:
        return "Elemento cerrado o PR borrador: no se modifica"
    if item is None:
        try:
            graphql(ADD_MUTATION, {"project": project_id, "content": content_id})
        except GraphQLError as error:
            if not is_duplicate(error):
                raise
        # El auto-add integrado puede haber añadido el elemento simultáneamente.
        eligible, item = locate_item(content_id, project_id, kind)
        if not eligible:
            return "Elemento cerrado o PR borrador: no se modifica el estado"
        if item is None:
            raise RuntimeError("No se pudo recuperar el elemento añadido al proyecto")
    current = (item.get("fieldValueByName") or {}).get("name")
    if current == desired_status or (kind == "issue" and current):
        return "El estado existente se conserva"
    graphql(STATUS_MUTATION, {
        "project": project_id, "item": item["id"], "field": field_id, "option": option_id
    })
    return f"Estado actualizado: {desired_status}"


def main():
    kind = os.environ.get("CONTENT_KIND", "")
    owner = os.environ.get("PROJECT_OWNER", "")
    number = os.environ.get("PROJECT_NUMBER", "")
    content_id = os.environ.get("CONTENT_ID", "")
    if kind not in {"issue", "pr"} or not owner or not number.isdigit() or not content_id:
        raise RuntimeError("Faltan datos válidos del proyecto o del elemento")
    if not os.environ.get("GH_TOKEN"):
        raise RuntimeError("Falta el secret de Actions PROJECT_TOKEN")
    print(sync(kind, owner, int(number), content_id))


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, KeyError) as error:
        print(f"Error de sincronización: {error}", file=sys.stderr)
        sys.exit(1)
