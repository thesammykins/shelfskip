//! A forward-only merge of provider-sorted library pages. Routing owns source
//! permissions and matching policy; emitted rows keep their original IDs.
use shelfskip_core::Item;
use std::{
    cmp::Ordering,
    collections::{HashMap, HashSet, VecDeque},
};

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum DateOrder {
    Added,
    Released,
    Title,
    Reverse,
    Year,
    OldestYear,
    OldestAdded,
    OldestReleased,
    Rank,
}

#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub(super) struct Source {
    pub scope: String,
    pub library: String,
}

pub(super) struct Row {
    pub source: Source,
    pub item: Item,
}

struct Lane {
    source: Source,
    next: Option<usize>,
    rows: VecDeque<Item>,
    rank: usize,
    pending: bool,
    unavailable: bool,
}

pub(super) struct Merge {
    order: DateOrder,
    lanes: Vec<Lane>,
    seen: HashSet<(String, String)>,
    representatives: Vec<Row>,
    by_work_id: HashMap<String, Vec<usize>>,
}

impl Merge {
    pub fn new(order: DateOrder, sources: impl IntoIterator<Item = Source>) -> Self {
        Self {
            order,
            lanes: sources
                .into_iter()
                .map(|source| Lane {
                    source,
                    next: Some(0),
                    rows: VecDeque::new(),
                    rank: 0,
                    pending: false,
                    unavailable: false,
                })
                .collect(),
            seen: HashSet::new(),
            representatives: Vec::new(),
            by_work_id: HashMap::new(),
        }
    }

    pub fn begin_page(&mut self) {
        for lane in &mut self.lanes {
            lane.unavailable = false;
        }
    }

    pub fn cancel_pending(&mut self) {
        for lane in &mut self.lanes {
            lane.pending = false;
        }
    }

    pub fn requests(&mut self) -> Vec<(Source, usize)> {
        self.lanes
            .iter_mut()
            .filter_map(|lane| {
                let next = lane.next?;
                if lane.pending || lane.unavailable || !lane.rows.is_empty() {
                    return None;
                }
                lane.pending = true;
                Some((lane.source.clone(), next))
            })
            .collect()
    }

    pub fn receive(&mut self, source: &Source, mut rows: Vec<Item>, next: Option<usize>) {
        let Some(lane) = self
            .lanes
            .iter_mut()
            .find(|l| &l.source == source && l.pending)
        else {
            return;
        };
        // Stable for equal dates within a provider; ties across providers follow slot order.
        if self.order != DateOrder::Rank {
            rows.sort_by(|a, b| compare(self.order, b, a));
        }
        lane.rank = lane.next.unwrap_or_default();
        lane.rows.extend(rows);
        lane.next = next.filter(|&offset| lane.next.is_some_and(|previous| offset > previous));
        lane.pending = false;
    }

    pub fn unavailable(&mut self, source: &Source) {
        if let Some(lane) = self.lanes.iter_mut().find(|l| &l.source == source) {
            lane.pending = false;
            lane.unavailable = true;
        }
    }

    pub fn has_more(&self) -> bool {
        self.lanes
            .iter()
            .any(|l| l.next.is_some() || !l.rows.is_empty())
    }

    pub fn waiting(&self) -> bool {
        self.lanes
            .iter()
            .any(|l| l.next.is_some() && l.rows.is_empty() && !l.unavailable)
    }

    pub fn pop(
        &mut self,
        allow_pending: bool,
        mut take_match: impl FnMut(&Row, &Row) -> bool,
    ) -> Option<Row> {
        loop {
            if !allow_pending && self.waiting() {
                return None;
            }
            let lane = self
                .lanes
                .iter_mut()
                .filter(|l| !l.rows.is_empty())
                .reduce(|left, right| {
                    let right_first = if self.order == DateOrder::Rank {
                        right.rank < left.rank
                    } else {
                        compare(
                            self.order,
                            right.rows.front().unwrap(),
                            left.rows.front().unwrap(),
                        )
                        .is_gt()
                    };
                    if right_first { right } else { left }
                })?;
            let item = lane.rows.pop_front().unwrap();
            lane.rank += 1;
            if !self
                .seen
                .insert((lane.source.scope.clone(), item.id.clone()))
            {
                continue;
            }
            let row = Row {
                source: lane.source.clone(),
                item,
            };
            if row
                .item
                .work_ids
                .iter()
                .filter_map(|key| self.by_work_id.get(key))
                .flatten()
                .map(|&index| &self.representatives[index])
                .any(|first| take_match(first, &row))
            {
                continue;
            }
            let index = self.representatives.len();
            for id in &row.item.work_ids {
                self.by_work_id.entry(id.clone()).or_default().push(index);
            }
            self.representatives.push(Row {
                source: row.source.clone(),
                item: row.item.clone(),
            });
            return Some(row);
        }
    }
}

fn compare(order: DateOrder, left: &Item, right: &Item) -> Ordering {
    fn oldest<T: Ord>(left: &Option<T>, right: &Option<T>) -> Ordering {
        match (left, right) {
            (Some(left), Some(right)) => right.cmp(left),
            _ => left.is_some().cmp(&right.is_some()),
        }
    }
    match order {
        DateOrder::Added => left.added_at.cmp(&right.added_at),
        DateOrder::Released => left.release_date.cmp(&right.release_date),
        DateOrder::Title => right.title.to_lowercase().cmp(&left.title.to_lowercase()),
        DateOrder::Reverse => left.title.to_lowercase().cmp(&right.title.to_lowercase()),
        DateOrder::Year => left.year.cmp(&right.year),
        DateOrder::OldestYear => oldest(&left.year, &right.year),
        DateOrder::OldestAdded => oldest(&left.added_at, &right.added_at),
        DateOrder::OldestReleased => oldest(&left.release_date, &right.release_date),
        DateOrder::Rank => Ordering::Equal,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn source(scope: &str) -> Source {
        Source {
            scope: scope.into(),
            library: "movies".into(),
        }
    }

    fn title(id: &str, date: Option<u16>, ids: &[&str]) -> Item {
        serde_json::from_value(json!({
            "id":id,"title":id,"kind":"Movie","work_ids":ids,"duration":0,"resume":0,
            "watched":false,"favorite":false,"added_at":date,
            "release_date":date.map(|d| format!("{}-01-01",1900+d))
        }))
        .unwrap()
    }

    #[test]
    fn both_date_orders_refill_the_source_that_runs_out_first() {
        for order in [DateOrder::Added, DateOrder::Released] {
            let a = source("a");
            let b = source("b");
            let mut merge = Merge::new(order, [a.clone(), b.clone()]);
            assert_eq!(merge.requests(), [(a.clone(), 0), (b.clone(), 0)]);
            merge.receive(
                &a,
                vec![title("A90", Some(90), &[]), title("A50", Some(50), &[])],
                Some(2),
            );
            merge.receive(
                &b,
                vec![title("B100", Some(100), &[]), title("B80", Some(80), &[])],
                Some(2),
            );
            let take = |m: &mut Merge| m.pop(false, |_, _| false).map(|row| row.item.id);
            for id in ["B100", "A90", "B80"] {
                assert_eq!(take(&mut merge).as_deref(), Some(id));
            }
            assert_eq!(take(&mut merge), None);
            assert_eq!(merge.requests(), [(b.clone(), 2)]);
            merge.receive(
                &b,
                vec![title("B70", Some(70), &[]), title("B60", Some(60), &[])],
                None,
            );
            for id in ["B70", "B60", "A50"] {
                assert_eq!(take(&mut merge).as_deref(), Some(id));
            }
            assert_eq!(merge.requests(), [(a.clone(), 2)]);
            merge.receive(
                &a,
                vec![title("A40", Some(40), &[]), title("A10", Some(10), &[])],
                None,
            );
            for id in ["A40", "A10"] {
                assert_eq!(take(&mut merge).as_deref(), Some(id));
            }
            assert!(!merge.has_more());
        }
    }

    #[test]
    fn three_sources_keep_ties_late_copies_and_missing_dates_stable() {
        let a = source("a");
        let b = source("b");
        let c = source("c");
        let mut merge = Merge::new(DateOrder::Released, [a.clone(), b.clone(), c.clone()]);
        assert_eq!(merge.requests().len(), 3);
        merge.receive(
            &a,
            vec![
                title("unknown", None, &[]),
                title("first", Some(80), &["tmdb:1"]),
            ],
            None,
        );
        merge.receive(&b, vec![title("tie", Some(80), &["tmdb:2"])], None);
        assert!(merge.pop(false, |_, _| false).is_none());
        let mut copies = vec![];
        let mut take = |m: &mut Merge, cutoff| {
            m.pop(cutoff, |old, extra| {
                if !super::super::same_work(&old.item, &extra.item) {
                    return false;
                }
                copies.push((
                    old.source.scope.clone(),
                    old.item.id.clone(),
                    extra.source.scope.clone(),
                    extra.item.id.clone(),
                ));
                true
            })
            .map(|row| row.item.id)
        };
        assert_eq!(take(&mut merge, true).as_deref(), Some("first"));
        assert_eq!(take(&mut merge, true).as_deref(), Some("tie"));
        merge.begin_page();
        merge.receive(
            &c,
            vec![
                title("late-new", Some(100), &[]),
                title("copy", Some(90), &["tmdb:1"]),
            ],
            Some(2),
        );
        assert_eq!(take(&mut merge, false).as_deref(), Some("late-new"));
        assert_eq!(take(&mut merge, false), None);
        assert_eq!(merge.requests(), [(c.clone(), 2)]);
        merge.unavailable(&c);
        assert_eq!(take(&mut merge, false).as_deref(), Some("unknown"));
        assert!(merge.requests().is_empty());
        merge.begin_page();
        assert_eq!(merge.requests(), [(c, 2)]);
        assert_eq!(
            copies,
            [("a".into(), "first".into(), "c".into(), "copy".into())]
        );
    }
}
