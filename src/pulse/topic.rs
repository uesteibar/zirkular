//! What an issue is about: its top parent, else a start of title that two
//! issues of a project share, else itself.

use std::collections::{HashMap, HashSet};

use crate::model::{Issue, IssueId, IssueLink, LinkKind, Project};

use super::text::capital;

/// How long the words before `:` or `·` may be to name a topic.
const PREFIX: std::ops::RangeInclusive<usize> = 2..=28;

/// What sets a prefix apart from the rest of a title.
const SEPARATORS: [char; 2] = [':', '·'];

pub struct Topic {
    /// Tells one topic from another.
    pub id: String,
    pub name: String,
    /// The topic is one issue and no more.
    pub solo: bool,
}

pub struct Topics {
    of: HashMap<IssueId, Topic>,
    /// Titles without a prefix that only repeats the project's name.
    bare: HashMap<IssueId, String>,
    parents: HashSet<IssueId>,
}

impl Topics {
    /// `issues` come in one fixed order: it breaks ties.
    pub fn new(projects: &[Project], issues: &[&Issue], links: &[IssueLink]) -> Topics {
        let bare: HashMap<IssueId, String> = issues
            .iter()
            .map(|i| {
                let project = projects.iter().find(|p| p.id == i.project_id);
                (i.id(), without_name(&i.title, project.map(|p| &*p.name)))
            })
            .collect();
        let by_id: HashMap<IssueId, &Issue> = issues.iter().map(|i| (i.id(), *i)).collect();
        let parent: HashMap<IssueId, IssueId> = links
            .iter()
            .filter(|l| l.kind == LinkKind::Parent)
            .map(|l| {
                let id = |key: &str| IssueId::new(&l.project_id, key);
                (id(&l.from), id(&l.to))
            })
            .filter(|(child, parent)| by_id.contains_key(child) && by_id.contains_key(parent))
            .collect();
        let mut children: HashMap<&IssueId, Vec<&Issue>> = HashMap::new();
        for issue in issues {
            if let Some(parent) = parent.get(&issue.id()) {
                children.entry(parent).or_default().push(issue);
            }
        }
        let trees = trees(issues, &parent, &children);

        let in_tree = |id: &IssueId| parent.contains_key(id) || children.contains_key(id);
        let mut loose: HashMap<(&str, String), usize> = HashMap::new();
        for issue in issues.iter().filter(|i| !in_tree(&i.id())) {
            if let Some(prefix) = prefix(&bare[&issue.id()]) {
                let shared = (issue.project_id.as_str(), prefix.to_lowercase());
                *loose.entry(shared).or_default() += 1;
            }
        }

        let tree_topic = |root: &IssueId| Topic {
            id: format!("tree {}", root.as_str()),
            name: trees
                .get(root)
                .cloned()
                .unwrap_or_else(|| by_id[root].title.clone()),
            solo: false,
        };
        let of = issues
            .iter()
            .map(|issue| {
                let id = issue.id();
                let alone = || Topic {
                    id: format!("issue {}", id.as_str()),
                    name: bare[&id].clone(),
                    solo: true,
                };
                let topic = if in_tree(&id) {
                    tree_topic(&root_of(&id, &parent))
                } else if let Some(prefix) = prefix(&bare[&id]) {
                    let low = prefix.to_lowercase();
                    let mut homes = trees.iter().filter(|(root, name)| {
                        name.to_lowercase() == low && root.project() == issue.project_id
                    });
                    match (homes.next(), homes.next()) {
                        (Some((root, _)), None) => tree_topic(root),
                        _ if loose.get(&(&*issue.project_id, low.clone())) > Some(&1) => Topic {
                            id: format!("prefix {} {low}", issue.project_id),
                            name: prefix,
                            solo: false,
                        },
                        _ => alone(),
                    }
                } else {
                    alone()
                };
                (id, topic)
            })
            .collect::<HashMap<_, _>>();
        // One topic, one name: the one its first issue gives it.
        let mut names: HashMap<String, String> = HashMap::new();
        let mut of = of;
        for issue in issues {
            if let Some(topic) = of.get_mut(&issue.id()) {
                let name = names
                    .entry(topic.id.clone())
                    .or_insert_with(|| topic.name.clone());
                topic.name.clone_from(name);
            }
        }
        let parents = children.keys().map(|id| (*id).clone()).collect();
        Topics { of, bare, parents }
    }

    /// The topic of one of the issues it was made from.
    pub fn of(&self, id: &IssueId) -> &Topic {
        &self.of[id]
    }

    /// Its title as a page shows it.
    pub fn title(&self, id: &IssueId) -> &str {
        &self.bare[id]
    }

    pub fn has_sub_issues(&self, id: &IssueId) -> bool {
        self.parents.contains(id)
    }
}

/// The short name of every top parent: what most of its children's titles start
/// with, else its own title. Two that come out alike keep their own titles.
fn trees(
    issues: &[&Issue],
    parent: &HashMap<IssueId, IssueId>,
    children: &HashMap<&IssueId, Vec<&Issue>>,
) -> HashMap<IssueId, String> {
    let roots = issues
        .iter()
        .filter(|i| children.contains_key(&i.id()) && !parent.contains_key(&i.id()));
    let short: Vec<(&Issue, String)> = roots
        .map(|root| {
            let under = &children[&root.id()];
            let mut shared: Vec<(String, usize)> = Vec::new();
            for found in under.iter().filter_map(|c| prefix(&c.title)) {
                match shared.iter_mut().find(|(prefix, _)| *prefix == found) {
                    Some((_, times)) => *times += 1,
                    None => shared.push((found, 1)),
                }
            }
            // The first of the most common ones.
            let most = shared.iter().rev().max_by_key(|(_, times)| *times);
            let name = match most {
                Some((prefix, times)) if times * 2 > under.len() => prefix.clone(),
                _ => root.title.clone(),
            };
            (*root, name)
        })
        .collect();
    let mut taken: HashMap<String, usize> = HashMap::new();
    for (_, name) in &short {
        *taken.entry(name.to_lowercase()).or_default() += 1;
    }
    short
        .into_iter()
        .map(|(root, name)| {
            let alike = taken[&name.to_lowercase()] > 1;
            (root.id(), if alike { root.title.clone() } else { name })
        })
        .collect()
}

fn root_of(id: &IssueId, parent: &HashMap<IssueId, IssueId>) -> IssueId {
    let mut seen = HashSet::new();
    let mut at = id;
    while let Some(up) = parent.get(at) {
        if !seen.insert(at) {
            break;
        }
        at = up;
    }
    at.clone()
}

/// The two halves of `Name: rest` or `Name · rest`.
fn split(title: &str) -> Option<(&str, &str)> {
    let at = title.find(SEPARATORS)?;
    let name = title[..at].trim_end();
    let mut after = title[at..].chars();
    after.next();
    let rest = after.as_str();
    (PREFIX.contains(&name.chars().count()) && rest.starts_with(char::is_whitespace))
        .then(|| (name, rest.trim_start()))
}

/// The words a title starts with before `:` or `·`, without a number at their
/// end: `Sprint 2: …` is `Sprint`.
fn prefix(title: &str) -> Option<String> {
    let name = split(title)?.0.trim();
    let unnumbered = name.trim_end_matches(|c: char| c.is_ascii_digit());
    let numbered = unnumbered.len() < name.len() && unnumbered.ends_with(char::is_whitespace);
    let name = if numbered {
        unnumbered.trim_end()
    } else {
        name
    };
    Some(name.to_string())
}

/// The title without the project's own name in front, which says nothing.
fn without_name(title: &str, project: Option<&str>) -> String {
    match (split(title), project) {
        (Some((name, rest)), Some(project))
            if !rest.is_empty() && name.trim().to_lowercase() == project.to_lowercase() =>
        {
            capital(rest)
        }
        _ => title.to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_prefix_is_the_words_before_a_colon_or_a_dot_in_the_middle() {
        assert_eq!(prefix("Login: form").as_deref(), Some("Login"));
        assert_eq!(prefix("Login · form").as_deref(), Some("Login"));
        assert_eq!(prefix("Sprint 2: form").as_deref(), Some("Sprint"));
        assert_eq!(prefix("Web3: form").as_deref(), Some("Web3"));
        assert_eq!(prefix("Ratio 3:4 is off"), None);
        assert_eq!(prefix("A: too short"), None);
        assert_eq!(prefix("No prefix here"), None);
    }
}
