package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
public class RussianSpeechTextTest {
    @Test public void clockInflection() {
        assertEquals("Сейчас двадцать один час тридцать пять минут, сэр.",RussianSpeechText.time(21,35));
        assertEquals("Сейчас два часа две минуты, сэр.",RussianSpeechText.time(2,2));
        assertEquals("Сейчас ноль часов ноль минут, сэр.",RussianSpeechText.time(0,0));
        assertEquals("Сейчас одиннадцать часов двадцать одна минута, сэр.",RussianSpeechText.time(11,21));
        for(int h=0;h<24;h++)for(int m=0;m<60;m++)assertFalse(RussianSpeechText.time(h,m).isEmpty());
    }
    @Test public void boundedText() {
        assertFalse(NeuralSpeech.validText(null));
        assertFalse(NeuralSpeech.validText("  "));
        assertFalse(NeuralSpeech.validText(new String(new char[241])));
        assertTrue(NeuralSpeech.validText("Готов, сэр."));
    }
    @Test public void variedResponses() {
        assertNotEquals(RussianSpeechText.ready(0),RussianSpeechText.ready(1));
        assertNotEquals(RussianSpeechText.dismiss(0),RussianSpeechText.dismiss(1));
    }
}
