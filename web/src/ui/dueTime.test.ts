import { describe, expect, it } from 'vitest'
import { fling, FULL_SPEED, glide, laterBy, parseTime, startTime, stepAt, stepOf } from './dueTime'

describe('parseTime', () => {
  it.each([
    ['15', '15:00'],
    ['7', '07:00'],
    ['1530', '15:30'],
    ['930', '09:30'],
    ['15:30', '15:30'],
    ['07:40', '07:40'],
    ['3pm', '15:00'],
    ['3:30 pm', '15:30'],
    [' 3:30 PM ', '15:30'],
    ['12am', '00:00'],
    ['12pm', '12:00'],
    ['noon', '12:00'],
    ['midnight', '00:00'],
  ])('reads %j as %s', (text, time) => expect(parseTime(text)).toBe(time))

  it.each(['', '24', '99', '15:60', '13pm', '0am', '15:3', 'soon', '-3', '153045'])('refuses %j', (text) => expect(parseTime(text)).toBeNull())
})

describe('startTime', () => {
  const at = (h: number, m: number) => new Date(2026, 11, 22, h, m)

  it('is the next full hour on today, and 09:00 on another day', () => {
    expect(startTime('2026-12-22', at(11, 40))).toBe('12:00')
    expect(startTime('2026-12-24', at(11, 40))).toBe('09:00')
  })

  it('stays inside today late in the evening', () => {
    expect(startTime('2026-12-22', at(23, 20))).toBe('23:00')
  })
})

describe('laterBy', () => {
  it('goes to the next or previous quarter from a time between two', () => {
    expect(laterBy('07:40', 15)).toBe('07:45')
    expect(laterBy('07:40', -15)).toBe('07:30')
    expect(laterBy('07:45', 15)).toBe('08:00')
  })

  it('keeps the minutes when it moves by an hour', () => {
    expect(laterBy('07:40', 60)).toBe('08:40')
    expect(laterBy('07:40', -60)).toBe('06:40')
  })

  it('stays inside the day', () => {
    expect(laterBy('23:45', 15)).toBe('23:45')
    expect(laterBy('23:50', 60)).toBe('23:50')
    expect(laterBy('00:10', -15)).toBe('00:00')
    expect(laterBy('00:30', -60)).toBe('00:00')
  })
})

describe('the place of a time on the ruler', () => {
  it('is exact between two steps, and a place reads as its nearest step', () => {
    expect(stepOf('07:45')).toBe(31)
    expect(stepOf('07:40')).toBeCloseTo(30.667, 3)
    expect(stepAt(30.4)).toBe('07:30')
    expect(stepAt(30.6)).toBe('07:45')
  })
})

describe('fling', () => {
  /** The place of a fling after each of its frames, until it rests. */
  const run = (from: number, speed: number, frame = 16) => {
    const at = fling(from, speed)
    const places = [from]
    for (let t = frame; t < 5_000; t += frame) {
      const { place, resting } = at(t)
      places.push(place)
      if (resting) return places
    }
    throw new Error('never rests')
  }

  it('coasts the way it was thrown and rests on a step', () => {
    const places = run(46.3, 0.05)
    const rest = places.at(-1)!
    expect(Number.isInteger(rest)).toBe(true)
    expect(rest).toBeGreaterThan(48)
    expect(places).toEqual([...places].sort((a, b) => a - b))
  })

  it('let go still, goes to the nearest step', () => {
    expect(run(46.3, 0).at(-1)).toBe(46)
    expect(run(46.6, 0).at(-1)).toBe(47)
  })

  it('rests on the same step whatever the frame rate of the screen', () => {
    expect(run(20, 0.1, 8).at(-1)).toBe(run(20, 0.1, 33).at(-1))
  })

  it('stops at both ends of the day, and no throw is faster than full speed', () => {
    expect(run(90, FULL_SPEED).at(-1)).toBe(95)
    expect(run(4, -FULL_SPEED).at(-1)).toBe(0)
    expect(run(10, FULL_SPEED * 9).at(-1)).toBe(run(10, FULL_SPEED).at(-1))
  })
})

describe('glide', () => {
  it('goes from one place to another without passing it, and rests on it, between two steps too', () => {
    const at = glide(46, stepOf('07:40'))
    const places = [0, 16, 50, 120, 300, 900].map((ms) => at(ms).place)
    expect(places[0]).toBe(46)
    expect(places).toEqual([...places].sort((a, b) => b - a))
    expect(at(900)).toEqual({ place: stepOf('07:40'), resting: true })
  })
})

describe('a ruler with a last step', () => {
  it('rests there when thrown past it', () => expect(fling(30, FULL_SPEED, 40)(Infinity).place).toBe(40))
})
